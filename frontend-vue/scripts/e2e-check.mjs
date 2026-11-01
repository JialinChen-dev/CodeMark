/**
 * 端到端验证脚本（开发工具，可删除）
 * ------------------------------------------------------------
 * 为什么需要它：
 *   单元测试只覆盖纯函数（时间格式化、错误码、假数据契约），
 *   完全没验证「浏览器里真的渲染出内容」以及「交互真的生效」。
 *   MSW 是 Service Worker，只在浏览器里工作，node 环境测不到。
 *
 * 覆盖内容：
 *   1. 首页首屏渲染（10 条 / 12 标签 / 分页按钮 / 无控制台错误）
 *   2. 加载更多 → 追加而不重复
 *   3. 类型筛选 → 结果全部符合类型
 *   4. 最热排序 → 第一条与「最新」不同
 *   5. 标签筛选 → 结果都带该标签，再次点击可取消
 *
 * 用法: node scripts/e2e-check.mjs [url] [outfile.png]
 */

import { spawn } from 'node:child_process'
import { writeFileSync, mkdirSync, existsSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { tmpdir } from 'node:os'
import { setTimeout as sleep } from 'node:timers/promises'

const URL_TO_CHECK = process.argv[2] ?? 'http://127.0.0.1:5173/'
const OUT_PNG = process.argv[3] ?? 'e2e-home.png'
const PORT = 9222

/** 去掉末尾斜杠的基址，拼接各页路径时用 */
const BASE = URL_TO_CHECK.replace(/\/$/, '')

const BROWSERS = [
  'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
  'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
]

const browserPath = BROWSERS.find((p) => existsSync(p))
if (!browserPath) {
  console.error('未找到 Chrome 或 Edge')
  process.exit(2)
}

/**
 * ⚠️ 浏览器数据目录必须放在**项目目录之外**。
 *
 * 踩过的坑：放在 ./e2e-profile 时，Vite 的文件监听器会去 watch Chrome 的
 * GPUPersistentCache/*.db，而那个文件被 Chrome 独占锁定 →
 * Vite 抛 EBUSY 并直接崩掉整个 dev server。
 */
const PROFILE_DIR = join(tmpdir(), 'codemark-e2e-profile')

const child = spawn(
  browserPath,
  [
    '--headless=new',
    `--remote-debugging-port=${PORT}`,
    '--no-first-run',
    '--no-default-browser-check',
    '--disable-gpu',
    '--window-size=1440,1200',
    `--user-data-dir=${PROFILE_DIR}`,
    'about:blank',
  ],
  { stdio: 'ignore' },
)

const cleanup = () => {
  try {
    child.kill()
  } catch {
    /* 已退出 */
  }
}
process.on('exit', cleanup)

async function waitForTarget() {
  for (let i = 0; i < 50; i++) {
    try {
      const res = await fetch(`http://127.0.0.1:${PORT}/json/list`)
      const targets = await res.json()
      const page = targets.find((t) => t.type === 'page')
      if (page?.webSocketDebuggerUrl) return page.webSocketDebuggerUrl
    } catch {
      /* 还没起来 */
    }
    await sleep(200)
  }
  throw new Error('调试端口未就绪')
}

const ws = new WebSocket(await waitForTarget())
await new Promise((resolve, reject) => {
  ws.addEventListener('open', resolve, { once: true })
  ws.addEventListener('error', reject, { once: true })
})

let nextId = 1
const pending = new Map()
const consoleErrors = []
const pageErrors = []

ws.addEventListener('message', (event) => {
  const msg = JSON.parse(event.data)

  if (msg.id && pending.has(msg.id)) {
    pending.get(msg.id)(msg)
    pending.delete(msg.id)
    return
  }

  if (msg.method === 'Runtime.consoleAPICalled' && msg.params.type === 'error') {
    consoleErrors.push(
      msg.params.args.map((a) => a.value ?? a.description ?? '').join(' '),
    )
  }

  if (msg.method === 'Runtime.exceptionThrown') {
    pageErrors.push(
      msg.params.exceptionDetails.exception?.description ??
        msg.params.exceptionDetails.text,
    )
  }
})

function send(method, params = {}) {
  const id = nextId++
  ws.send(JSON.stringify({ id, method, params }))
  return new Promise((resolve, reject) => {
    // 超时保护：没有它时，响应一旦没回来就会永久挂住，只能看到"进程卡住"
    const timer = setTimeout(() => {
      pending.delete(id)
      reject(new Error(`${method} 超时未响应`))
    }, 15000)

    pending.set(id, (msg) => {
      clearTimeout(timer)
      // 必须检查 CDP 错误：否则调用方拿到 undefined，
      // 错误会以「某字段莫名是 undefined」的形式跑到很远的地方才炸
      if (msg.error) {
        reject(new Error(`${method} 失败: ${JSON.stringify(msg.error)}`))
        return
      }
      resolve(msg)
    })
  })
}

/**
 * 在页面里执行表达式并取回值（CDP 结构是 { result: { result: { value } } }）。
 *
 * ⚠️ 这里必须**显式报告**页面内抛出的异常，而不是返回 undefined。
 * 踩过的坑：表达式里发生异常时，CDP 会把错误放在 `result.exceptionDetails`，
 * 而 `result.result.value` 就是 undefined —— 于是 `JSON.stringify(...)`
 * 那类表达式会让调用方在 `JSON.parse(undefined)` 处炸掉，
 * 报错信息是 "undefined is not valid JSON"，完全看不出真正的原因。
 * 现在会把页面内的异常原样抛出来，直接指到出错的那一行表达式。
 */
async function evaluate(expression) {
  const response = await send('Runtime.evaluate', {
    expression,
    returnByValue: true,
    awaitPromise: true,
  })

  const details = response?.result?.exceptionDetails
  if (details) {
    throw new Error(
      `页面内表达式抛出异常: ${details.exception?.description ?? details.text}`,
    )
  }

  return response?.result?.result?.value
}

/** 采集首页的确定性快照字段 */
const SNAPSHOT_EXPR = `JSON.stringify({
  articles: document.querySelectorAll('article').length,
  ids: [...document.querySelectorAll('.card__link')].map(a => a.getAttribute('href')),
  types: [...document.querySelectorAll('.card__type')].map(e => e.textContent.trim()),
  // ⚠️ Day14 修正：标签早已从右栏移到工具栏，class 是 .tag-pill，
  // 旧选择器 .rail-tags__btn 在前端源码里根本不存在 —— 这是 e2e 与前端 DOM 的漂移，
  // 表现为"右栏渲染 12 个标签 — 实际 0"，且后续依赖标签的用例直接抛错。
  tagButtons: document.querySelectorAll('.tag-pill').length,
  chips: document.querySelectorAll('.chip').length,
  pendingPanels: document.querySelectorAll('.pending').length,
  totalText: (document.querySelector('.toolbar__count')||{}).textContent || '',
  moreText: (document.querySelector('.feed__more button')||{}).textContent || '',
  bottomText: (document.querySelector('.feed__more p')||{}).textContent || '',
})`

/**
 * 从元素取文本。
 *
 * ⚠️ 不要写 `(document.querySelector(x)||{}).textContent.trim()` ——
 * 元素不存在时 `textContent` 是 undefined，`.trim()` 会抛
 * "Cannot read properties of undefined"，整条断言还没跑就炸了，
 * 而报错信息完全看不出是"元素没找到"。用 String(... ?? '') 包一层。
 */
const textOf = (selector) =>
  `String((document.querySelector(${JSON.stringify(selector)})||{}).textContent ?? '').trim()`

async function snapshot() {
  return JSON.parse(await evaluate(SNAPSHOT_EXPR))
}

/** 按文字点击工具栏/侧栏里的按钮 */
/**
 * 比较前先把空白全部去掉。
 *
 * Day14：标签按钮的文案是「标签名 + 计数 span」拼出来的，模板里带换行时
 * textContent 会变成 "Redis\n  3"，与 'Redis3' 精确比永远不等 ——
 * 表现是"找不到按钮"，而页面上看得见那个按钮，非常误导。
 */
const clickByText = async (selector, text) => {
  const ok = await evaluate(`(() => {
    const norm = (s) => String(s ?? '').replace(/\\s+/g, '')
    const nodes = [...document.querySelectorAll(${JSON.stringify(selector)})]
    const target = nodes.find((n) => norm(n.textContent) === norm(${JSON.stringify(text)}))
    if (!target) return false
    target.click()
    return true
  })()`)
  if (!ok) throw new Error(`找不到按钮: ${selector} / ${text}`)
  await sleep(900)
}

const results = []
function check(name, condition, detail = '') {
  results.push({ name, pass: Boolean(condition), detail })
  console.log(`${condition ? 'PASS' : 'FAIL'}  ${name}${detail ? ' — ' + detail : ''}`)
}

/* ============================================================
   开始验证
   ============================================================ */

await send('Runtime.enable')
await send('Page.enable')
await send('Page.navigate', { url: URL_TO_CHECK })
await sleep(3800) // 等 MSW 注册 + 接口返回 + Vue 挂载

/* ---------- 1. 首屏 ---------- */
const first = await snapshot()
console.log('\n--- 首屏 ---')
console.log(JSON.stringify(first, null, 0))

/**
 * 从真接口取基线，而不是把数据集形状写死在断言里。
 *
 * Day14 教训：摘掉 mock 后 e2e 全线变红，原因是断言里写死了 30 条 / 12 个标签 /
 * Redis 3 条 —— 那是**数据量基线漂移**，跟字段漂移是同一类问题，只是它不体现在
 * 字段上，机器也永远不会报错。现在所有"应该是多少"都从接口问，e2e 只验证
 * "页面上显示的，和接口说的，是不是同一件事"。
 */
const BASELINE = JSON.parse(
  await evaluate(`(async () => {
    const j = (r) => r.json()
    const list = await fetch('/api/content/contents?page=1&size=1').then(j)
    const tags = await fetch('/api/content/tags').then(j)
    const videos = await fetch('/api/content/contents?page=1&size=1&type=2').then(j)
    const tagList = tags.data || []
    const redis = tagList.find((t) => t.tagName === 'Redis')
    return JSON.stringify({
      total: list?.data?.total ?? 0,
      tagCount: tagList.length,
      videoTotal: videos?.data?.total ?? 0,
      // 模板是 "# {{ tagName }}<span>{{ contentCount }}</span>"，
      // 去掉空白后正好是 "#Redis3" —— 与 clickByText 的归一化口径一致
      redisLabel: redis ? '#' + redis.tagName + redis.contentCount : null,
      redisCount: redis ? redis.contentCount : 0,
      latestId: list?.data?.records?.[0]?.id ? String(list.data.records[0].id) : null,
    })
  })()`),
)
console.log('基线:', JSON.stringify(BASELINE))

check('首屏渲染 10 条（默认每页 10）', first.articles === 10, `实际 ${first.articles}`)
check('标签数量与接口一致', first.tagButtons === BASELINE.tagCount, `页面 ${first.tagButtons} / 接口 ${BASELINE.tagCount}`)
check('工具栏有 5 个筛选片', first.chips === 5, `实际 ${first.chips}`)
check('没有残留骨架屏/待实现面板', first.pendingPanels === 0)
check('总数与接口的 total 一致', first.totalText.includes(String(BASELINE.total)), `${first.totalText} / 接口 ${BASELINE.total}`)
check('出现"加载更多"按钮', first.moreText.includes('加载更多'), first.moreText)
check('默认按最新排序：首条是接口返回的第一条', Boolean(BASELINE.latestId) && first.ids[0]?.includes(BASELINE.latestId), `页面 ${first.ids[0]} / 接口 ${BASELINE.latestId}`)
// 原断言是「首屏全为图文（视频应排在更早）」，那是把 mock 数据的排序结果当成了规则。
// 真实数据按时间倒序，视频完全可能出现在首屏 —— 该验证的是「每张卡都渲染出了合法的类型标签」，
// 而不是「数据恰好长成某个样子」。
check('每张卡都渲染出类型标签', first.types.length === first.articles && first.types.every((t) => t === '图文' || t === '视频'), first.types.join('/'))

/* ---------- 2. 加载更多 ---------- */
console.log('\n--- 加载更多 ---')
await clickByText('.feed__more button', '加载更多')
const afterMore = await snapshot()
check('加载更多后变成 20 条', afterMore.articles === 20, `实际 ${afterMore.articles}`)
check(
  '没有重复条目（分页切片正确）',
  new Set(afterMore.ids).size === afterMore.ids.length,
  `${afterMore.ids.length} 条 / ${new Set(afterMore.ids).size} 个唯一 id`,
)
check(
  '原有条目保持在原位（追加而非重排）',
  afterMore.ids.slice(0, 10).join() === first.ids.join(),
)

/* ---------- 3. 类型筛选 ---------- */
console.log('\n--- 类型筛选：视频 ---')
await clickByText('.chip', '视频')
const videos = await snapshot()
check('点击视频后结果全部为视频', videos.types.length > 0 && videos.types.every((t) => t === '视频'), videos.types.join('/'))
check('视频总数比全部少', Number(String(videos.totalText).replace(/\D/g, '')) < BASELINE.total, `${videos.totalText} / 全部 ${BASELINE.total}`)
check('视频总数与接口一致', Number(String(videos.totalText).replace(/\D/g, '')) === BASELINE.videoTotal, `${videos.totalText} / 接口 ${BASELINE.videoTotal}`)
check('筛选后回到第 1 页（10 条）', videos.articles <= 10, `实际 ${videos.articles}`)

/* ---------- 4. 最热排序 ---------- */
console.log('\n--- 排序：最热 ---')
await clickByText('.chip', '全部')
await clickByText('.chip', '最热')
const hot = await snapshot()
check('最热排序改变了首条（与最新不同）', hot.ids[0] !== first.ids[0], `最新首条 ${first.ids[0]} → 最热首条 ${hot.ids[0]}`)

/* ---------- 5. 标签筛选 ---------- */
console.log('\n--- 标签筛选：Redis ---')
await clickByText('.chip', '最新')
await clickByText('.tag-pill', BASELINE.redisLabel ?? 'Redis')
const byTag = await snapshot()
check('标签筛选条数与标签上的计数一致', byTag.articles === BASELINE.redisCount, `实际 ${byTag.articles} / 计数 ${BASELINE.redisCount}`)
check('总数同步为筛选条数', byTag.totalText.includes(String(BASELINE.redisCount)), byTag.totalText)

console.log('\n--- 再次点击同一标签可取消筛选 ---')
await clickByText('.tag-pill', BASELINE.redisLabel ?? 'Redis')
const cancelled = await snapshot()
check('取消筛选后恢复全部', cancelled.totalText.includes(String(BASELINE.total)), cancelled.totalText)

/* ============================================================
   详情页
   ============================================================ */
console.log('\n--- 详情页：从列表点进去 ---')

// 点击第一条标题，走 RouterLink
await evaluate(`(() => {
  const link = document.querySelector('.card__link')
  if (!link) return false
  link.click()
  return true
})()`)
await sleep(2000)

const detailSnapshot = async () =>
  JSON.parse(
    await evaluate(`JSON.stringify({
      url: location.pathname,
      title: (document.querySelector('.detail__title')||{}).textContent || '',
      type: (document.querySelector('.detail__type')||{}).textContent || '',
      author: (document.querySelector('.detail__author')||{}).textContent || '',
      tags: [...document.querySelectorAll('.detail__tag')].map(e => e.textContent.trim()),
      // Day14 修正：正文由 ProseText 组件渲染，产出的是原生标签
      // （<div class="prose"><p>…<pre><code>…），不再有 .prose__text / .prose__code
      paragraphs: document.querySelectorAll('.prose p').length,
      codeBlocks: document.querySelectorAll('.prose pre').length,
      codeText: (document.querySelector('.prose pre code')||{}).textContent || '',
      hasVideo: !!document.querySelector('.stage__player'),
      likeText: (document.querySelector('.like')||{}).textContent || '',
      likeOn: !!document.querySelector('.like--on'),
      likePressed: (document.querySelector('.like')||{}).getAttribute?.('aria-pressed') || '',
      commentsPending: document.querySelectorAll('.detail__comments .pending').length,
      backLink: !!(document.querySelector('.detail__back')),
    })`),
  )

const detail = await detailSnapshot()
console.log(JSON.stringify(detail))

check('URL 变成 /content/{id}', /^\/content\/\d{19}$/.test(detail.url), detail.url)
check('标题渲染（非空且与列表一致）', detail.title.length > 0, detail.title.slice(0, 24))
check('类型标记为图文', detail.type === '图文', detail.type)
check('作者渲染', detail.author.length > 0, detail.author)
check('标签渲染', detail.tags.length > 0, detail.tags.join('/'))
check('正文段落渲染', detail.paragraphs > 0, `${detail.paragraphs} 段`)
check('代码块被单独切出来（不是混在正文里）', detail.codeBlocks === 1, `${detail.codeBlocks} 块`)
check('代码块内容非空', detail.codeText.length > 0)
check('图文不渲染视频播放器', detail.hasVideo === false)
check('有点赞按钮', detail.likeText.length > 0, detail.likeText.trim())
check('有返回内容流入口', detail.backLink)

/* ---------- 未登录点赞 → 跳登录并带回跳地址 ---------- */
console.log('\n--- 未登录点赞应引导登录 ---')
await evaluate(`document.querySelector('.like').click()`)
await sleep(1200)
const afterGuard = await evaluate(`location.pathname + location.search`)
check(
  '未登录点赞跳转到登录页并带上回跳地址',
  String(afterGuard).startsWith('/login') && String(afterGuard).includes('redirect'),
  String(afterGuard),
)

/* ---------- 已登录点赞：乐观更新 + 服务端校准 ---------- */
console.log('\n--- 已登录点赞 ---')

/**
 * 注入一个假 token 来模拟已登录。
 *
 * 这是刻意的黑盒做法：不 mock 掉 auth store，而是直接给 http 层提供 token，
 * 从而真实走通「store 持久化 → token 注入 → 请求带 Authorization」这条链路。
 * 如果 token 结构或字段名错了，接口会返回 401，下面的断言就会失败 ——
 * 所以这一步同时也是对鉴权链路的检验。
 *
 * ⚠️ 场景之间会互相影响：前面的用例会 removeItem 清掉会话，
 * 所以每个需要登录态的段落都必须**显式**调用它，不能依赖"上一步是登录的"。
 * （曾经正因为依赖了这一假设，通知中心的用例跑到了登录页上。）
 *
 * @param userId 想以谁的身份登录。默认普通用户；
 *   后台相关的用例要传管理员 id —— 项目的假数据规则是「id 末位为 0 = 管理员」。
 */
/**
 * 真实登录，拿到后端签发的 token。
 *
 * Day14 修正：以前这里是**伪造一个未签名的假 token** 塞进 sessionStorage。
 * 摘掉 /me 的 mock 之后这条路的后果变了 —— 真网关会验签，假 token 打 /me 拿到 401，
 * 前端的 bootstrap 随即清掉会话，于是"已登录"的用例全跑在登出态上，
 * 表现为 `aria-pressed=`（元素压根没渲染）而不是"断言失败"，极难定位。
 *
 * 教训和摘 mock 是同一条：**用假规则做的验证，通过了也不能证明什么。**
 * 假 token 之所以曾经有效，只是因为 /me 那时由 mock 提供、不验签。
 */
const login = async (user = 'day14probe', password = 'Test123456') => {
  // 允许传 19 位 userId：种子账号的 username 统一是 seed_<id 后 6 位>
  const username = /^\d{15,}$/.test(String(user)) ? 'seed_' + String(user).slice(-6) : user
  const res = await evaluate(`(async () => {
    const resp = await fetch('/api/user/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: ${JSON.stringify(username)}, password: ${JSON.stringify(password)} }),
    })
    // 先取文本再 parse：直接 resp.json() 遇到空响应体会抛
    // "Unexpected end of JSON input"，把真正的线索（状态码）全埋掉
    const body = await resp.text()
    let r = null
    try { r = JSON.parse(body) } catch { /* 留着 body 原样返回 */ }
    if (!r || r.code !== 200 || !r.data?.token) {
      return JSON.stringify({ ok: false, status: resp.status, body: String(body).slice(0, 200) })
    }
    sessionStorage.setItem('codemark.session', JSON.stringify({
      auth: {
        token: r.data.token,
        userId: String(r.data.userId),
        nickname: r.data.nickname ?? '',
        profile: null, bootstrapping: false, bootstrapped: false,
      },
    }))
    return JSON.stringify({ ok: true, userId: r.data.userId })
  })()`)
  const parsed = JSON.parse(res)
  if (!parsed.ok) throw new Error(`登录失败(${username}): ${JSON.stringify(parsed)}`)
  return parsed
}

await login()

// 重新进入详情页（带上刚注入的会话）
await send('Page.navigate', { url: `${URL_TO_CHECK.replace(/\/$/, '')}/content/1920000000000000001` })
await sleep(3000)

const beforeLike = await detailSnapshot()
// ⚠️ 用 === 而不是 includes('true')：
// 'false'.includes('true') 竟然是 true —— 子串判断在这里正好会骗人
check(
  '已登录时点赞按钮为未点赞态',
  beforeLike.likeText.length > 0 && beforeLike.likePressed === 'false',
  `aria-pressed=${beforeLike.likePressed}`,
)

const countOf = (text) => Number(String(text).replace(/[^\d]/g, ''))
const beforeCount = countOf(beforeLike.likeText)

await evaluate(`document.querySelector('.like').click()`)
await sleep(1500)
const afterLike = await detailSnapshot()

check('点赞后按钮进入已点赞态', afterLike.likeOn === true)
check('aria-pressed 同步为 true（无障碍状态不能漏）', afterLike.likePressed === 'true', afterLike.likePressed)
check(
  '点赞数 +1',
  countOf(afterLike.likeText) === beforeCount + 1,
  `${beforeCount} → ${countOf(afterLike.likeText)}`,
)

/* ---------- 刷新后点赞状态仍在（内存态在同一页面会话内保持） ---------- */
console.log('\n--- 取消点赞 ---')
await evaluate(`document.querySelector('.like').click()`)
await sleep(1500)
const afterUnlike = await detailSnapshot()

check('取消后回到未点赞态', afterUnlike.likeOn === false)
check('aria-pressed 同步为 false', afterUnlike.likePressed === 'false', afterUnlike.likePressed)
check(
  '点赞数回到原值',
  countOf(afterUnlike.likeText) === beforeCount,
  `${beforeCount} → ${countOf(afterUnlike.likeText)}`,
)

/* ---------- 视频详情 ---------- */
console.log('\n--- 视频详情页 ---')
const VIDEO_URL = `${BASE}/content/1920000000000000003`
await send('Page.navigate', { url: VIDEO_URL })
await sleep(2800)
const videoDetail = await detailSnapshot()
check('视频详情渲染播放器', videoDetail.hasVideo === true)
check('视频类型标记为视频', videoDetail.type === '视频', videoDetail.type)

/* ============================================================
   弹幕
   ============================================================ */
console.log('\n--- 弹幕 ---')

const danmakuSnapshot = async () =>
  JSON.parse(
    await evaluate(`JSON.stringify({
      layerExists: !!document.querySelector('.stage__danmaku'),
      onScreen: document.querySelectorAll('.danmaku__item').length,
      onScreenTexts: [...document.querySelectorAll('.danmaku__item')].map(e => e.textContent),
      toggleText: (document.querySelector('.stage__toggle')||{}).textContent || '',
      togglePressed: (document.querySelector('.stage__toggle')||{}).getAttribute?.('aria-pressed') || '',
      barText: (document.querySelector('.stage__bar')||{}).textContent || '',
      sendInput: !!document.querySelector('.send__input'),
      sendPlaceholder: (document.querySelector('.send__input')||{}).placeholder || '',
      sendTime: (document.querySelector('.send__time')||{}).textContent || '',
      sendDisabled: (document.querySelector('.send button')||{}).disabled ?? null,
    })`),
  )

const dm0 = await danmakuSnapshot()
console.log(JSON.stringify(dm0))

/** 从状态栏文案里取出弹幕总数 */
const dmTotalOf = (barText) =>
  Number((String(barText).match(/(\d+) 条弹幕/) ?? [])[1] ?? -1)

check('弹幕层已挂载', dm0.layerExists === true)
check('弹幕开关显示"弹幕开"', dm0.toggleText.includes('弹幕开'), dm0.toggleText)
check('弹幕开关 aria-pressed 为 true', dm0.togglePressed === 'true')
// 不断言精确条数：种子数据按内容 id 做了时间偏移，条数是实现细节。
// 断言"加载到了可观数量"即可，不写死数字（写死只会在改数据时反复误报）
check(
  '弹幕列表已加载（数量合理）',
  dmTotalOf(dm0.barText) > 50,
  dm0.barText.trim(),
)
check('有发送弹幕输入框', dm0.sendInput === true)
check('空输入时发送按钮禁用', dm0.sendDisabled === true)

/**
 * 把播放位置拖到 18.25 秒。
 *
 * 种子弹幕在 18.2s 附近有内容，而 seek 的补发窗口是 0.4 秒，
 * 所以应该能看到紧邻的那些弹幕被渲染出来。
 *
 * 这是对「seek 补发」整条链路的真实验证：
 *   currentTime 赋值 → seeking/seeked 事件 → 调度器 seek()
 *   → 渲染层 spawn() → DOM 出现 .danmaku__item
 *
 * 前提是视频能真正加载 —— 所以测试用的视频地址指向本地的
 * public/e2e-sample.mp4（一个真实的短视频），而不是后端不存在的
 * /media/video/... 。否则 <video> 加载失败、时长未知、seeked 永不触发，
 * 这条链路就完全测不到。
 */
await evaluate(`(() => {
  const v = document.querySelector('.stage__player')
  if (!v) return false
  v.currentTime = 18.25
  return true
})()`)
await sleep(1500)

const dmAfterSeek = await danmakuSnapshot()
console.log(
  JSON.stringify({
    onScreen: dmAfterSeek.onScreen,
    texts: dmAfterSeek.onScreenTexts,
    sendTime: dmAfterSeek.sendTime,
  }),
)

check(
  'seek 到有弹幕的时间点后，弹幕被渲染出来',
  dmAfterSeek.onScreen > 0,
  `${dmAfterSeek.onScreen} 条：${dmAfterSeek.onScreenTexts.join(' / ')}`,
)
check(
  '发送框显示的是当前播放时间（不是 00:00）',
  dmAfterSeek.sendTime.trim() !== '00:00' && dmAfterSeek.sendTime.trim().length > 0,
  dmAfterSeek.sendTime.trim(),
)

/* 关闭弹幕应清空屏幕上已有的弹幕 */
await clickByText('.stage__toggle', '弹幕开')
await sleep(500)
const dmOff = await danmakuSnapshot()
check('关闭弹幕后开关文案变为"弹幕关"', dmOff.toggleText.includes('弹幕关'), dmOff.toggleText)
check('关闭弹幕后清空屏幕上的弹幕', dmOff.onScreen === 0, `实际 ${dmOff.onScreen}`)
check('关闭弹幕后 aria-pressed 为 false', dmOff.togglePressed === 'false')

await clickByText('.stage__toggle', '弹幕关')
await sleep(500)

/* 已登录发送弹幕 */
console.log('\n--- 发送弹幕（已登录） ---')
await login()

await send('Page.navigate', { url: VIDEO_URL })
await sleep(3000)

const loggedInSnapshot = await danmakuSnapshot()
check(
  '已登录时提示可以发弹幕',
  loggedInSnapshot.sendPlaceholder.includes('发一条弹幕'),
  loggedInSnapshot.sendPlaceholder,
)

const beforeSend = loggedInSnapshot
const totalBefore = dmTotalOf(beforeSend.barText)

await evaluate(`(() => {
  const input = document.querySelector('.send__input')
  const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set
  setter.call(input, 'E2E 发的测试弹幕')
  input.dispatchEvent(new Event('input', { bubbles: true }))
  return input.value
})()`)
await sleep(600)

await evaluate(`document.querySelector('.send button').click()`)
await sleep(1800)

const afterSend = await danmakuSnapshot()
const totalAfter = dmTotalOf(afterSend.barText)

check(
  '发送后弹幕总数 +1',
  totalAfter === totalBefore + 1,
  `${totalBefore} → ${totalAfter}`,
)
check(
  '刚发的弹幕立即出现在屏幕上（不依赖播放状态）',
  afterSend.onScreenTexts.some((t) => t.includes('E2E 发的测试弹幕')),
  afterSend.onScreenTexts.slice(0, 5).join(' / '),
)
check(
  '发送后输入框被清空',
  (await evaluate(`document.querySelector('.send__input').value`)) === '',
)

/* 频率限制：立刻再发一条应被拒绝 */
await evaluate(`(() => {
  const input = document.querySelector('.send__input')
  const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set
  setter.call(input, '紧接着又发一条')
  input.dispatchEvent(new Event('input', { bubbles: true }))
  return true
})()`)
await sleep(500)
await evaluate(`document.querySelector('.send button').click()`)
await sleep(1500)
const afterSecond = await danmakuSnapshot()
const totalSecond = dmTotalOf(afterSecond.barText)
check(
  '3 秒内连续发送被频率限制拦住（总数不变）',
  totalSecond === totalAfter,
  `${totalAfter} → ${totalSecond}`,
)

/* ============================================================
   评论区
   ============================================================ */
console.log('\n--- 评论区 ---')

// 用图文详情页测评论（不涉及视频加载，更快更稳）
const ARTICLE_URL = `${BASE}/content/1920000000000000001`
await send('Page.navigate', { url: ARTICLE_URL })
await sleep(2800)

const commentSnapshot = async () =>
  JSON.parse(
    await evaluate(`JSON.stringify({
      sectionExists: !!document.querySelector('.cs'),
      countText: (document.querySelector('.cs__count')||{}).textContent || '',
      rootCount: document.querySelectorAll('.cs__list > .cmt').length,
      replyCount: document.querySelectorAll('.cmt--reply').length,
      toggleButtons: [...document.querySelectorAll('.cmt__action--toggle')].map(e => e.textContent.trim()),
      firstAuthor: (document.querySelector('.cmt__author')||{}).textContent || '',
      emptyText: (document.querySelector('.cs__state')||{}).textContent || '',
      composeExists: !!document.querySelector('.cs__compose textarea'),
      composePlaceholder: (document.querySelector('.cs__compose textarea')||{}).placeholder || '',
      replyBoxExists: !!document.querySelector('.cs__reply'),
      replyBoxTarget: (document.querySelector('.cs__reply-name')||{}).textContent || '',
      replyToMarks: [...document.querySelectorAll('.cmt__reply-to')].map(e => e.textContent.trim()),
      myBadges: document.querySelectorAll('.cmt__badge').length,
    })`),
  )

const cs0 = await commentSnapshot()
console.log(JSON.stringify(cs0))

check('评论区已渲染', cs0.sectionExists === true)
check('根评论已加载', cs0.rootCount > 0, `实际 ${cs0.rootCount}`)
check('评论总数与根评论数一致', Number(cs0.countText) === cs0.rootCount, `计数 ${cs0.countText} / 列表 ${cs0.rootCount}`)
check('有"展开 N 条回复"按钮', cs0.toggleButtons.some((t) => t.includes('展开')), cs0.toggleButtons.join(' / '))
check('默认不展开回复（懒加载）', cs0.replyCount === 0, `实际 ${cs0.replyCount}`)
check('作者昵称已渲染', cs0.firstAuthor.length > 0, cs0.firstAuthor)
check('有评论输入框', cs0.composeExists === true)

/* ---------- 展开回复 ---------- */
console.log('\n--- 展开回复 ---')
await evaluate(`(() => {
  const btn = [...document.querySelectorAll('.cmt__action--toggle')].find(b => b.textContent.includes('展开'))
  if (!btn) return false
  btn.click()
  return true
})()`)
await sleep(1400)

const csExpanded = await commentSnapshot()
console.log(JSON.stringify({ replyCount: csExpanded.replyCount, marks: csExpanded.replyToMarks }))

check('展开后回复被渲染', csExpanded.replyCount > 0, `实际 ${csExpanded.replyCount}`)
check(
  '回复上的"回复 @某人"标记已渲染（2 层结构的信息载体）',
  csExpanded.replyToMarks.length > 0,
  csExpanded.replyToMarks.join(' / '),
)
check(
  '展开后按钮文案变为"收起回复"',
  csExpanded.toggleButtons.some((t) => t.includes('收起')),
  csExpanded.toggleButtons.join(' / '),
)

/* 收起再展开不应重复请求（数据已在本地） */
await evaluate(`(() => {
  const btn = [...document.querySelectorAll('.cmt__action--toggle')].find(b => b.textContent.includes('收起'))
  if (btn) btn.click()
  return true
})()`)
await sleep(500)
const csCollapsed = await commentSnapshot()
check('收起后回复从 DOM 移除', csCollapsed.replyCount === 0, `实际 ${csCollapsed.replyCount}`)

/* ---------- 未登录发表评论应引导登录 ---------- */
console.log('\n--- 未登录发评论 ---')
await evaluate(`sessionStorage.removeItem('codemark.session')`)
await send('Page.navigate', { url: ARTICLE_URL })
await sleep(2600)

await evaluate(`(() => {
  const ta = document.querySelector('.cs__compose textarea')
  const setter = Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype, 'value').set
  setter.call(ta, '未登录也想评论')
  ta.dispatchEvent(new Event('input', { bubbles: true }))
  return true
})()`)
await sleep(600)
await evaluate(`(() => {
  const btn = [...document.querySelectorAll('.cs__compose button')].find(b => b.textContent.includes('发表评论'))
  if (btn) btn.click()
  return true
})()`)
await sleep(1500)

const commentGuardUrl = await evaluate(`location.pathname + location.search`)
check(
  '未登录发评论跳转登录并带回跳地址',
  String(commentGuardUrl).startsWith('/login') && String(commentGuardUrl).includes('redirect'),
  String(commentGuardUrl),
)

/* ---------- 已登录发表评论 ---------- */
console.log('\n--- 已登录发评论 ---')
await login()

await send('Page.navigate', { url: ARTICLE_URL })
await sleep(2800)

const beforePost = await commentSnapshot()

await evaluate(`(() => {
  const ta = document.querySelector('.cs__compose textarea')
  const setter = Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype, 'value').set
  setter.call(ta, 'E2E 自动化测试发的评论')
  ta.dispatchEvent(new Event('input', { bubbles: true }))
  return true
})()`)
await sleep(600)
await evaluate(`(() => {
  const btn = [...document.querySelectorAll('.cs__compose button')].find(b => b.textContent.includes('发表评论'))
  if (btn) btn.click()
  return true
})()`)
await sleep(2000)

const afterPost = await commentSnapshot()
console.log(JSON.stringify({ before: beforePost.rootCount, after: afterPost.rootCount, badges: afterPost.myBadges }))

check(
  '发表后根评论数 +1',
  afterPost.rootCount === beforePost.rootCount + 1,
  `${beforePost.rootCount} → ${afterPost.rootCount}`,
)
check(
  '新评论出现在列表最前面',
  (await evaluate(`(document.querySelector('.cmt__text')||{}).textContent || ''`)).includes(
    'E2E 自动化测试发的评论',
  ),
)
check('自己的评论带"我"标记', afterPost.myBadges > 0, `实际 ${afterPost.myBadges}`)
check(
  '发表后计数同步 +1',
  Number(afterPost.countText) === Number(beforePost.countText) + 1,
  `${beforePost.countText} → ${afterPost.countText}`,
)
check(
  '发表后输入框被清空',
  (await evaluate(`document.querySelector('.cs__compose textarea').value`)) === '',
)

/* ---------- 回复：验证层级规则 ---------- */
console.log('\n--- 回复（层级规则） ---')

// 先对第一条（自己的）评论... 不能回复自己，所以回复别人的
const beforeReply = await commentSnapshot()
await evaluate(`(() => {
  const rows = [...document.querySelectorAll('.cs__list > .cmt')]
  // 找一条不是自己发的评论（没有"我"标记）
  const target = rows.find(r => !r.querySelector('.cmt__badge'))
  if (!target) return false
  const btn = [...target.querySelectorAll('.cmt__action')].find(b => b.textContent.trim() === '回复')
  if (!btn) return false
  btn.click()
  return true
})()`)
await sleep(900)

const replyBox = await commentSnapshot()
check('点"回复"后出现回复输入框', replyBox.replyBoxExists === true)
check('回复框显示回复目标', replyBox.replyBoxTarget.length > 0, replyBox.replyBoxTarget)

await evaluate(`(() => {
  const ta = document.querySelector('.cs__reply textarea')
  const setter = Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype, 'value').set
  setter.call(ta, 'E2E 自动化测试发的回复')
  ta.dispatchEvent(new Event('input', { bubbles: true }))
  return true
})()`)
await sleep(600)
await evaluate(`(() => {
  const btn = [...document.querySelectorAll('.cs__reply button')].find(b => b.textContent.trim() === '回复')
  if (btn) btn.click()
  return true
})()`)
await sleep(2000)

const afterReply = await commentSnapshot()
check(
  '回复后根评论数不变（回复不新增根评论）',
  afterReply.rootCount === beforeReply.rootCount,
  `${beforeReply.rootCount} → ${afterReply.rootCount}`,
)
check('回复后自动展开该讨论', afterReply.replyCount > 0, `实际 ${afterReply.replyCount}`)
check(
  '回复内容已渲染',
  (await evaluate(`[...document.querySelectorAll('.cmt__text')].some(e => e.textContent.includes('E2E 自动化测试发的回复'))`)) === true,
)
check('回复框已关闭', (await commentSnapshot()).replyBoxExists === false)

/* ---------- 回复的回复应归一到同一根评论（不产生第 3 层） ---------- */
console.log('\n--- 回复的回复：验证不会出现第 3 层 ---')

const depthBefore = await evaluate(`(() => {
  // 统计整棵评论树的实际嵌套深度
  const measure = (el) => {
    let max = 0
    el.querySelectorAll('.cmt').forEach(child => {
      max = Math.max(max, 1 + measure(child))
    })
    return max
  }
  const roots = [...document.querySelectorAll('.cs__list > .cmt')]
  return Math.max(...roots.map(measure))
})()`)

check(
  '评论区嵌套深度不超过 2 层',
  Number(depthBefore) <= 2,
  `实际最大嵌套 ${depthBefore} 层`,
)

// 点某条"回复"的回复按钮，验证它仍归到同一根讨论下
const clickedReplyOfReply = await evaluate(`(() => {
  const reply = document.querySelector('.cmt--reply')
  if (!reply) return false
  const btn = [...reply.querySelectorAll('.cmt__action')].find(b => b.textContent.trim() === '回复')
  if (!btn) return false
  btn.click()
  return true
})()`)

if (clickedReplyOfReply) {
  await sleep(900)
  await evaluate(`(() => {
    const ta = document.querySelector('.cs__reply textarea')
    const setter = Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype, 'value').set
    setter.call(ta, 'E2E 第三层尝试')
    ta.dispatchEvent(new Event('input', { bubbles: true }))
    return true
  })()`)
  await sleep(500)
  await evaluate(`(() => {
    const btn = [...document.querySelectorAll('.cs__reply button')].find(b => b.textContent.trim() === '回复')
    if (btn) btn.click()
    return true
  })()`)
  await sleep(2000)

  const depthAfter = await evaluate(`(() => {
    const measure = (el) => {
      let max = 0
      el.querySelectorAll('.cmt').forEach(child => { max = Math.max(max, 1 + measure(child)) })
      return max
    }
    const roots = [...document.querySelectorAll('.cs__list > .cmt')]
    return Math.max(...roots.map(measure))
  })()`)

  check(
    '回复"回复"之后嵌套深度仍不超过 2 层（归一到根评论）',
    Number(depthAfter) <= 2,
    `实际最大嵌套 ${depthAfter} 层`,
  )
}

/* ---------- 删除评论 ---------- */
console.log('\n--- 删除评论 ---')
const beforeDelete = await commentSnapshot()

// 顺便记录删除接口的真实响应，失败时能直接看到原因（而不是只看到计数没变）
const deleteResponse = await evaluate(`(async () => {
  const rows = [...document.querySelectorAll('.cs__list > .cmt')]
  const mine = rows.find(r => r.querySelector('.cmt__badge'))
  if (!mine) return 'NO_OWN_COMMENT'
  const btn = [...mine.querySelectorAll('.cmt__action')].find(b => b.textContent.trim() === '删除')
  if (!btn) return 'NO_DELETE_BUTTON'
  btn.click()
  await new Promise(r => setTimeout(r, 600))
  const confirmBtn = [...document.querySelectorAll('.el-message-box button')].find(b => b.textContent.includes('删除'))
  if (!confirmBtn) {
    return 'NO_CONFIRM_BUTTON: ' + [...document.querySelectorAll('.el-message-box button')].map(b => b.textContent.trim()).join('|')
  }
  confirmBtn.click()
  return 'CLICKED'
})()`)
await sleep(1800)
console.log('删除操作:', deleteResponse)
console.log('删除后: 根评论', (await commentSnapshot()).rootCount, '(删除前', beforeDelete.rootCount, ')')

const afterDelete = await commentSnapshot()
check(
  '删除后根评论数恢复',
  afterDelete.rootCount === beforeDelete.rootCount - 1,
  `${beforeDelete.rootCount} → ${afterDelete.rootCount}`,
)

/* ---------- 不存在的内容 ---------- */
console.log('\n--- 不存在的内容 ---')
await send('Page.navigate', {
  url: `${URL_TO_CHECK.replace(/\/$/, '')}/content/1999999999999999999`,
})
await sleep(2200)
const missing = await evaluate(
  `(document.querySelector('.pending__title')||{}).textContent || ''`,
)
check('不存在的 id 显示友好空态而不是崩溃', String(missing).length > 0, String(missing))

/* ============================================================
   发布页（需要登录态；沿用上面注入的会话）
   ============================================================ */
console.log('\n--- 发布页 ---')

await send('Page.navigate', { url: `${BASE}/publish` })
await sleep(2600)

const publishSnapshot = async () =>
  JSON.parse(
    await evaluate(`JSON.stringify({
      url: location.pathname,
      heading: (document.querySelector('.publish__head h1')||{}).textContent || '',
      segments: [...document.querySelectorAll('.segmented__btn')].map(e => e.textContent.trim()),
      activeSegment: (document.querySelector('.segmented__btn--on')||{}).textContent || '',
      tagButtons: document.querySelectorAll('.tag').length,
      pickers: document.querySelectorAll('.picker').length,
      submitDisabled: (document.querySelector('.form__foot button')||{}).disabled ?? null,
      submitText: (document.querySelector('.form__foot button')||{}).textContent || '',
      videoPicker: [...document.querySelectorAll('.picker__label')].some(e => e.textContent.includes('视频')),
      errorText: (document.querySelector('.publish__alert')||{}).textContent || '',
      doneTitle: (document.querySelector('.done__title')||{}).textContent || '',
      doneDetail: (document.querySelector('.done__detail')||{}).textContent || '',
    })`),
  )

const pub = await publishSnapshot()
console.log(JSON.stringify(pub))

check('发布页可访问（已登录）', pub.url === '/publish', pub.url)
check('有两个内容类型分段', pub.segments.length === 2, pub.segments.join('/'))
check('默认选中图文', pub.activeSegment.includes('图文'), pub.activeSegment)
check('标签可多选渲染', pub.tagButtons === 12, `实际 ${pub.tagButtons}`)
check('默认只有封面一个上传区（图文不需要视频）', pub.pickers === 1, `实际 ${pub.pickers}`)
check('标题为空时提交按钮禁用', pub.submitDisabled === true, `disabled=${pub.submitDisabled}`)

/* 标题必填校验 */
await evaluate(`document.querySelector('.form__foot button').click()`)
await sleep(600)
const stillHere = await publishSnapshot()
check('标题为空时点提交不会跳走', stillHere.doneTitle === '')

/* 切到视频类型 → 出现视频上传区 */
await clickByText('.segmented__btn', '技术视频')
const videoMode = await publishSnapshot()
check('切到视频后出现视频上传区', videoMode.videoPicker === true)
check('视频模式下有两个上传区（视频 + 封面）', videoMode.pickers === 2, `实际 ${videoMode.pickers}`)

/* 视频模式且未上传视频时，提交应被禁用 */
check('视频未上传时提交按钮禁用', videoMode.submitDisabled === true)

/* 切回图文，填标题后应可提交 */
await clickByText('.segmented__btn', '图文笔记')
await evaluate(`(() => {
  const input = document.querySelector('.field input')
  const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set
  setter.call(input, 'E2E 测试：这条是自动化验证提交的')
  input.dispatchEvent(new Event('input', { bubbles: true }))
  return input.value
})()`)
await sleep(700)

const filled = await publishSnapshot()
check('填了标题后提交按钮可用', filled.submitDisabled === false, `disabled=${filled.submitDisabled}`)

/* 选两个标签 */
await evaluate(`(() => {
  const btns = [...document.querySelectorAll('.tag')].slice(0, 2)
  btns.forEach(b => b.click())
  return btns.length
})()`)
await sleep(500)

/* 提交 */
console.log('\n--- 提交发布 ---')
await evaluate(`document.querySelector('.form__foot button').click()`)
await sleep(2000)

const submitted = await publishSnapshot()
console.log(JSON.stringify({ doneTitle: submitted.doneTitle, doneDetail: submitted.doneDetail }))

check('提交后进入成功页', submitted.doneTitle.includes('审核'), submitted.doneTitle)
check(
  '成功页说明「审核通过后才展示」而不是含糊的发布成功',
  submitted.doneDetail.includes('审核通过'),
  submitted.doneDetail.slice(0, 60),
)
// 以前写死 /19\d{17}/ —— 那是 mock 数据集的 id 前缀（1920000000000000001）。
// 真后端用雪花算法，id 前缀由机器/时间决定，不再以 19 开头。
// 这里真正要验证的是「页面上给了一串可核对的数字编号」，不是「这串数字以 19 开头」。
check(
  '成功页给出内容编号（用户可核对）',
  /\d{16,}/.test(submitted.doneDetail),
  String(submitted.doneDetail).slice(0, 60),
)

/* 待审核内容不应出现在公开列表 */
await send('Page.navigate', { url: `${BASE}/` })
await sleep(3000)
const afterPublish = await snapshot()
check(
  '待审核内容不出现在公开列表（总数不变）',
  afterPublish.totalText.includes(String(BASELINE.total)),
  `${afterPublish.totalText} / 基线 ${BASELINE.total}`,
)
// 同上：首条的期望值从接口问，不写死 mock 的 id
check(
  '公开列表首条仍是原来那条',
  Boolean(BASELINE.latestId) && afterPublish.ids[0]?.includes(BASELINE.latestId),
  `页面 ${afterPublish.ids[0]} / 基线 ${BASELINE.latestId}`,
)

/* ---------- 未登录不能进发布页 ---------- */
console.log('\n--- 未登录访问发布页应跳登录 ---')
await evaluate(`sessionStorage.removeItem('codemark.session')`)
await send('Page.navigate', { url: `${BASE}/publish` })
await sleep(2600)
const publishGuardUrl = await evaluate(`location.pathname + location.search`)
check(
  '未登录访问 /publish 跳转到登录并带回跳地址',
  String(publishGuardUrl).startsWith('/login') && String(publishGuardUrl).includes('redirect'),
  String(publishGuardUrl),
)

/* ============================================================
   通知中心
   ============================================================ */

console.log('\n--- 通知中心 ---')

// 显式登录：上一段（未登录访问发布页）刚刚清掉了会话
await login()

const NOTIF_URL = `${BASE}/notifications`
await send('Page.navigate', { url: NOTIF_URL })
await sleep(2800)

const notifSnapshot = async () =>
  JSON.parse(
    await evaluate(`JSON.stringify({
      url: location.pathname + location.search,
      title: (document.querySelector('.nt__title')||{}).textContent || '',
      lede: (document.querySelector('.nt__lede')||{}).textContent || '',
      items: document.querySelectorAll('.nt__item').length,
      unread: document.querySelectorAll('.nt__item--unread').length,
      firstText: (document.querySelector('.nt__text')||{}).textContent || '',
      firstType: (document.querySelector('.nt__type')||{}).textContent || '',
      chips: [...document.querySelectorAll('.chip')].map(e => e.textContent.trim()),
      countText: (document.querySelector('.nt__count')||{}).textContent || '',
      moreText: (document.querySelector('.nt__more')||{}).textContent || '',
      markAllDisabled: (document.querySelector('.nt__head button')||{}).disabled ?? null,
      badgeText: (document.querySelector('.hdr__badge')||{}).textContent || '',
      bellExists: !!document.querySelector('.hdr__bell'),
      bellLabel: (document.querySelector('.hdr__bell')||{}).getAttribute?.('aria-label') || '',
      errorPanels: document.querySelectorAll('.nt__panel--error').length,
      emptyPanels: document.querySelectorAll('.nt__panel--empty').length,
      // 第一屏里第一条未读通知的 id（通过 aria-label 拿不到 id，改用文案前缀）
      firstUnreadText: (document.querySelector('.nt__item--unread .nt__text')||{}).textContent || '',
    })`),
  )

const nt0 = await notifSnapshot()
console.log(JSON.stringify(nt0))

check('通知页可访问（已登录）', nt0.url === '/notifications', nt0.url)
check('标题与说明已渲染', nt0.title === '通知' && nt0.lede.length > 0, `${nt0.title} / ${nt0.lede}`)
check('通知列表已加载 10 条（默认每页 10）', nt0.items === 10, `实际 ${nt0.items}`)
check('未读通知被标记（7 条未读）', nt0.unread === 7, `实际 ${nt0.unread}`)
check('通知文案已渲染', nt0.firstText.length > 0, nt0.firstText.slice(0, 30))
check('类型标记已渲染', nt0.firstType.length > 0, nt0.firstType)
check('有状态与类型两排筛选（共 7 个筛选片）', nt0.chips.length === 7, nt0.chips.join('/'))
check('总数显示 10 条', nt0.countText.includes('10'), nt0.countText)
check(
  '列表正常渲染（既没有错误面板也没有空态）',
  nt0.errorPanels === 0 && nt0.emptyPanels === 0,
  `错误 ${nt0.errorPanels} / 空态 ${nt0.emptyPanels}`,
)

/* ---------- 顶栏铃铛与红点 ---------- */
console.log('\n--- 顶栏铃铛 ---')
check('顶栏出现通知铃铛', nt0.bellExists === true)
check('铃铛上有未读数字 7', nt0.badgeText.trim() === '7', `实际 "${nt0.badgeText.trim()}"`)
check(
  '铃铛带无障碍说明（红点对读屏软件是隐形的）',
  nt0.bellLabel.includes('7') && nt0.bellLabel.includes('未读'),
  nt0.bellLabel,
)

/* ---------- 筛选 ---------- */
console.log('\n--- 通知筛选 ---')
await clickByText('.nt__filter-row:first-child .chip', '已读')
const ntRead = await notifSnapshot()
check('按"已读"筛选后只剩 3 条', ntRead.items === 3, `实际 ${ntRead.items}`)
check('筛选结果里没有未读项', ntRead.unread === 0, `实际 ${ntRead.unread}`)
check('筛选状态写进地址栏（刷新/分享不丢）', ntRead.url.includes('isRead=1'), ntRead.url)

await clickByText('.nt__filter-row:nth-child(2) .chip', '系统')
const ntSystem = await notifSnapshot()
check('再叠加类型筛选后只剩系统通知', ntSystem.items > 0 && ntSystem.items < 3, `实际 ${ntSystem.items}`)
check('地址栏同时带上 type', ntSystem.url.includes('type=3'), ntSystem.url)

await clickByText('.nt__filter-row:first-child .chip', '全部')
await clickByText('.nt__filter-row:nth-child(2) .chip', '全部')
const ntAll = await notifSnapshot()
check('清空筛选后恢复 10 条', ntAll.items === 10, `实际 ${ntAll.items}`)
check('清空筛选后地址栏不再带参数', !ntAll.url.includes('isRead'), ntAll.url)

/* ---------- 单条标记已读 ---------- */
console.log('\n--- 点击通知 ---')

/*
 * ⚠️ 这一段**不能**用 Page.navigate 回通知页。
 *
 * MSW 的假数据全在内存里，而 `Page.navigate` 是整页重新加载 ——
 * worker 重建、模块重新求值，所有已读状态归零。
 * 第一次跑的时候正是这么断言的（"回到通知页后未读数应为 6"），
 * 结果拿到 7，看起来像"标记已读没生效"，实际是**假数据存在内存里**决定的。
 * 这个限制本身是刻意保留的（见 data/notifications.ts 顶部注释），
 * 所以测试要顺着它写，而不是为了好测就改成 localStorage。
 *
 * 改用 SPA 内部跳转（点顶栏铃铛）回列表页，页面不重载，状态得以保留 ——
 * 这也更接近真实用户行为。
 */
const clicked = await evaluate(`(() => {
  const items = [...document.querySelectorAll('.nt__item--unread')]
  const target = items.find(el => el.querySelector('.nt__jump'))
  if (!target) return 'NO_TARGET'
  const text = target.querySelector('.nt__text').textContent
  target.querySelector('.nt__btn').click()
  return text.slice(0, 24)
})()`)
await sleep(2200)

const afterOpen = await evaluate(`({
  path: location.pathname,
  unreadBadge: (document.querySelector('.hdr__badge')||{}).textContent || '',
  bellLabel: (document.querySelector('.hdr__bell')||{}).getAttribute?.('aria-label') || '',
})`)
console.log('点击的通知:', clicked, '→', JSON.stringify(afterOpen))

check(
  '点通知跳到对应的内容详情页',
  /^\/content\/\d{19}$/.test(String(afterOpen.path)),
  String(afterOpen.path),
)
check(
  '跳转后顶栏红点立刻从 7 变成 6（乐观更新 + 服务端校准都对）',
  String(afterOpen.unreadBadge).trim() === '6',
  `实际 "${String(afterOpen.unreadBadge).trim()}"`,
)
check(
  '顶栏无障碍说明同步更新',
  String(afterOpen.bellLabel).includes('6 条未读'),
  String(afterOpen.bellLabel),
)

// 点铃铛回通知页：SPA 跳转，不重载，内存状态保留
await evaluate(`document.querySelector('.hdr__bell').click()`)
await sleep(2200)
const ntAfterRead = await notifSnapshot()
check('点铃铛能回到通知页', ntAfterRead.url === '/notifications', ntAfterRead.url)
check(
  '刚才点开的那条已不再计入未读（7 → 6）',
  ntAfterRead.unread === 6,
  `实际 ${ntAfterRead.unread}`,
)
check(
  '列表条数不变（标记已读不等于删除）',
  ntAfterRead.items === 10,
  `实际 ${ntAfterRead.items}`,
)

/* ---------- 全部已读 ---------- */
console.log('\n--- 全部已读 ---')
await evaluate(`(() => {
  const btn = [...document.querySelectorAll('.nt__head button')].find(b => b.textContent.includes('全部已读'))
  if (btn) btn.click()
  return true
})()`)
await sleep(1600)

const ntAllRead = await notifSnapshot()
check('全部已读后没有未读项', ntAllRead.unread === 0, `实际 ${ntAllRead.unread}`)
check('全部已读后列表仍是完整 10 条（标记已读不等于删除）', ntAllRead.items === 10, `实际 ${ntAllRead.items}`)
check('全部已读后铃铛红点消失', ntAllRead.badgeText.trim() === '', `实际 "${ntAllRead.badgeText.trim()}"`)
check('全部已读后按钮被禁用（没有未读可清）', ntAllRead.markAllDisabled === true)

await clickByText('.nt__filter-row:first-child .chip', '未读')
const ntEmpty = await notifSnapshot()
check(
  '切到"未读"筛选后显示的是空态面板，不是错误面板',
  ntEmpty.items === 0 && ntEmpty.emptyPanels === 1 && ntEmpty.errorPanels === 0,
  `${ntEmpty.items} 条 / 空态 ${ntEmpty.emptyPanels} / 错误 ${ntEmpty.errorPanels}`,
)

/* ---------- 未登录访问通知页应跳登录 ---------- */
console.log('\n--- 未登录访问通知页 ---')
await evaluate(`sessionStorage.removeItem('codemark.session')`)
await send('Page.navigate', { url: NOTIF_URL })
await sleep(2600)
const notifGuardUrl = await evaluate(`location.pathname + location.search`)
check(
  '未登录访问 /notifications 跳转登录并带回跳地址',
  String(notifGuardUrl).startsWith('/login') && String(notifGuardUrl).includes('redirect'),
  String(notifGuardUrl),
)

/* ---------- 未登录时顶栏不显示铃铛 ---------- */
// 用首页验证：首页的顶栏是真实渲染的（登录页不需要导航，布局不同）
await send('Page.navigate', { url: `${BASE}/` })
await sleep(2600)
const bellWhenLoggedOut = await evaluate(`!!document.querySelector('.hdr__bell')`)
check('未登录时顶栏没有铃铛（没有通知可看）', bellWhenLoggedOut === false)
check(
  '未登录时首页正常渲染（清理会话没有把页面弄崩）',
  (await evaluate(`document.querySelectorAll('article').length`)) === 10,
)

/* ============================================================
   管理后台
   ============================================================ */

console.log('\n--- 管理后台 ---')

/**
 * 后台用管理员身份测。
 *
 * ⚠️ 用真实存在于用户表里的管理员 id（`1910000000000000010`，末位为 0），
 * 不是随便编一个"看起来像管理员"的 id —— 后者会让"我在用户列表里"、
 * "不能禁用自己"这些断言全部落空，测了等于没测。
 */
const ADMIN_ID = '1910000000000000010'

/* ---------- 非管理员访问后台应被挡回首页 ---------- */
await login('1859234567890123456') // 普通用户
await send('Page.navigate', { url: `${BASE}/admin` })
await sleep(2600)
const adminGuardPath = await evaluate(`location.pathname`)
check(
  '非管理员访问 /admin 被守卫挡回首页（不是看到 403 空页面）',
  adminGuardPath === '/',
  String(adminGuardPath),
)
check(
  '非管理员看不到后台入口（不进下拉菜单）',
  (await evaluate(`!document.body.textContent.includes('管理后台')`)) === true,
)

/* ---------- 管理员进入后台 ---------- */
await login(ADMIN_ID)
await send('Page.navigate', { url: `${BASE}/admin` })
await sleep(3000)

const adminSnapshot = async () =>
  JSON.parse(
    await evaluate(`JSON.stringify({
      url: location.pathname,
      title: ${textOf('.admin__title')},
      modes: [...document.querySelectorAll('.mode')].map(e => String(e.textContent ?? '').trim()),
      activeMode: ${textOf('.mode--on')},
      chips: [...document.querySelectorAll('.chip')].map(e => String(e.textContent ?? '').trim()),
      rows: document.querySelectorAll('.table tbody tr').length,
      firstTitle: ${textOf('.table__link')},
      firstId: ${textOf('.table__id')},
      firstAuthor: ${textOf('.table__author')},
      firstStatus: ${textOf('.status')},
      /*
       * ⚠️ 必须限定在第一行内：写成 .table__actions .el-button 会把
       * 所有行的按钮都收进来（2 行就是 4 个），"每行两个操作"永远失败。
       * （这句话里也不能出现反引号 —— 整个表达式是模板字符串。）
       */
      actions: [...document.querySelectorAll('.table tbody tr:first-child .table__actions .el-button')].map(b => String(b.textContent ?? '').trim()),
      errorPanels: document.querySelectorAll('.panel .pending').length,
      emptyTitle: ${textOf('.panel__empty .pending__title')},
      hasSearch: !!document.querySelector('.search'),
    })`),
  )

const adm0 = await adminSnapshot()
console.log(JSON.stringify(adm0))

check('管理员可访问 /admin', adm0.url === '/admin', adm0.url)
check('页面标题渲染', adm0.title === '管理后台', adm0.title)
// 后台后来加了「标签管理」，写死 2 个模式会在加功能时变成假红灯。
// 该守住的是两个核心模式都在，而不是模式的个数。
check(
  '包含内容审核与用户管理两个模式',
  adm0.modes.includes('内容审核') && adm0.modes.includes('用户管理'),
  adm0.modes.join('/'),
)
check('默认停在内容审核', adm0.activeMode === '内容审核', adm0.activeMode)
check('审核队列默认只列待审核（2 条）', adm0.rows === 2, `实际 ${adm0.rows}`)
check('列表里是待审核状态', adm0.firstStatus === '待审核', adm0.firstStatus)
check('行首条有标题与作者', adm0.firstTitle.length > 0 && adm0.firstAuthor.length > 0)
check('每行有「通过 / 驳回」两个操作', adm0.actions.join('/') === '通过/驳回', adm0.actions.join('/'))
check('有搜索框', adm0.hasSearch === true)
check('没有错误面板', adm0.errorPanels === 0)

/* ---------- 审核：通过 ---------- */
console.log('\n--- 审核：通过一条 ---')
const approveTarget = adm0.firstTitle

await evaluate(`(() => {
  const btn = [...document.querySelectorAll('.table tbody tr')][0]
    .querySelector('.table__actions .el-button')
  btn.click()
  return true
})()`)
await sleep(2200)

const admApproved = await adminSnapshot()
console.log(JSON.stringify({ rows: admApproved.rows, first: admApproved.firstTitle }))

check(
  '通过后该条从待审核队列消失（2 → 1）',
  admApproved.rows === 1,
  `实际 ${admApproved.rows}`,
)
check(
  '队列里换成了另一条',
  admApproved.firstTitle !== approveTarget,
  `${approveTarget} → ${admApproved.firstTitle}`,
)

// 切到「已发布」应能看到刚通过的那条
await clickByText('.chip', '已发布')
const admPublished = await adminSnapshot()
check(
  '切到「已发布」能看到刚通过的那条',
  admPublished.firstTitle === approveTarget,
  `${admPublished.firstTitle}（期望 ${approveTarget}）`,
)

// 切到「已下架」：种子里那条推广内容
await clickByText('.chip', '已下架')
const admTakenDown = await adminSnapshot()
check('切到「已下架」能看到种子里那条已下架的', admTakenDown.rows === 1, `实际 ${admTakenDown.rows}`)
check('状态标记为已下架', admTakenDown.firstStatus === '已下架', admTakenDown.firstStatus)

await clickByText('.chip', '全部')
const admAll = await adminSnapshot()
check(
  '切到「全部」时列表能装下全部 33 条内容（size=50，不受分页干扰）',
  admAll.rows === 33,
  `实际 ${admAll.rows}`,
)

/* ---------- 驳回：理由必须填 ---------- */
console.log('\n--- 审核：驳回一条 ---')
await clickByText('.chip', '待审核')
const beforeReject = await adminSnapshot()
const rejectTarget = beforeReject.firstTitle
const rejectTargetId = beforeReject.firstId

await evaluate(`(() => {
  const row = [...document.querySelectorAll('.table tbody tr')][0]
  const btn = [...row.querySelectorAll('.table__actions .el-button')]
    .find(b => b.textContent.trim() === '驳回')
  btn.click()
  return true
})()`)
await sleep(1200)

const dialogSnapshot = await evaluate(`JSON.stringify({
  visible: !!document.querySelector('.el-message-box'),
  title: (document.querySelector('.el-message-box__title')||{}).textContent.trim() || '',
  hasInput: !!document.querySelector('.el-message-box__input input'),
  confirmText: (document.querySelector('.el-message-box__btns .el-button--primary')||{}).textContent.trim() || '',
})`)
const dlg = JSON.parse(dialogSnapshot)
console.log('驳回弹框:', dialogSnapshot)

check('点驳回弹出理由输入框', dlg.visible === true && dlg.hasInput === true)

// 空理由不能提交
await evaluate(`(() => {
  const btn = document.querySelector('.el-message-box__btns .el-button--primary')
  btn.click()
  return true
})()`)
await sleep(900)
const emptyReason = await evaluate(`JSON.stringify({
  stillOpen: !!document.querySelector('.el-message-box'),
  errorText: (document.querySelector('.el-message-box__errormsg')||{}).textContent.trim() || '',
})`)
const empty = JSON.parse(emptyReason)
check(
  '空理由被前端拦住（弹框不关，给出提示）',
  empty.stillOpen === true && empty.errorText.length > 0,
  empty.errorText,
)

// 填入理由后提交
await evaluate(`(() => {
  const input = document.querySelector('.el-message-box__input input')
  const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set
  setter.call(input, '标题与内容不符，且含推广链接')
  input.dispatchEvent(new Event('input', { bubbles: true }))
  return true
})()`)
await sleep(600)
await evaluate(`(() => {
  const btn = document.querySelector('.el-message-box__btns .el-button--primary')
  btn.click()
  return true
})()`)
await sleep(2200)

const admRejected = await adminSnapshot()
check(
  '驳回后该条也离开待审核队列',
  admRejected.firstTitle !== rejectTarget,
  `${rejectTarget} → ${admRejected.firstTitle}`,
)

await clickByText('.chip', '已下架')
const admRejectedList = await adminSnapshot()
check('「已下架」里能看到刚驳回的那条', admRejectedList.rows === 2, `实际 ${admRejectedList.rows}`)

/* ---------- 驳回理由会发给作者 ---------- */
console.log('\n--- 驳回后作者收到通知 ---')
console.log('被驳回的内容:', rejectTargetId, rejectTarget)

/*
 * ⚠️ 这里**不能**"换成作者登录"再断言，否则一定失败 —— 而且失败原因是环境的，
 * 不是代码的：审核人与作者必然是两个人，换成作者要整页重载，
 * 而**整页重载会把 MSW 的内存数据全部重置**（假数据不持久化，见 README 已知限制）。
 * 重载后刚产生的通知连同审核状态一起消失，看起来像"审核没发通知"。
 * 这个坑我实际踩了一次才定位到（e2e 报 FAIL，接口原始响应里确实没有那条通知）。
 *
 * 做法：**留在当前页面**，用作者的 token 直接调接口。
 * 这样既走的是真实的 MSW handler（不是绕过它），又不会触发重载。
 * 通知是给谁的由后端从 token 里解析，所以换 token 就等于换收件人。
 *
 * 跨用户的规则本身在 `admin-handlers.spec.ts` 里另有数据层测试，
 * 两层加起来的覆盖才算完整。
 */
const AUTHOR_TOKEN = await evaluate(`(() => {
  const b64url = (o) => btoa(JSON.stringify(o)).replace(/\\+/g,'-').replace(/\\//g,'_').replace(/=+$/,'')
  return b64url({alg:'HS256',typ:'JWT'}) + '.' + b64url({sub:'1910000000000000007',iat:1757500000,exp:9999999999}) + '.sig'
})()`)

const authorView = JSON.parse(
  await evaluate(`(async () => {
    const r = await fetch('/api/interaction/notifications?page=1&size=20', {
      headers: { Authorization: 'Bearer ' + ${JSON.stringify(AUTHOR_TOKEN)} },
    })
    const body = await r.json()
    return JSON.stringify({
      status: r.status,
      total: body.data.total,
      review: body.data.records.find(n => n.type === 3 && n.relatedId === ${JSON.stringify(rejectTargetId)}) || null,
    })
  })()`),
)
console.log('作者的审核通知:', JSON.stringify(authorView))

check('作者的通知接口可访问（200）', authorView.status === 200, String(authorView.status))
check(
  '作者收到了一条指向该内容的系统通知',
  authorView.review !== null,
  authorView.review ? 'found' : 'missing',
)
check(
  '驳回理由写在通知里（作者知道为什么没过）',
  String(authorView.review?.content ?? '').includes('推广链接'),
  String(authorView.review?.content ?? '').slice(0, 60),
)
check(
  '系统通知没有触发者（sender 为 null，前端据此不渲染头像）',
  authorView.review?.sender === null,
  JSON.stringify(authorView.review?.sender),
)
check(
  '通知是未读状态（新通知要能提醒到作者）',
  authorView.review?.isRead === 0,
  String(authorView.review?.isRead),
)
check(
  '作者的通知总数比种子多一条（10 → 11）',
  authorView.total === 11,
  String(authorView.total),
)

/* ---------- 用户管理 ---------- */
console.log('\n--- 用户管理 ---')
await login(ADMIN_ID)
await send('Page.navigate', { url: `${BASE}/admin` })
await sleep(2800)
await clickByText('.mode', '用户管理')

const usersSnapshot = async () =>
  JSON.parse(
    await evaluate(`JSON.stringify({
      activeMode: ${textOf('.mode--on')},
      headers: [...document.querySelectorAll('.table th')].map(e => String(e.textContent ?? '').trim()),
      rows: document.querySelectorAll('.table tbody tr').length,
      nicknames: [...document.querySelectorAll('.table__nickname')].map(e => String(e.textContent ?? '').trim()),
      usernames: [...document.querySelectorAll('.table__username')].map(e => String(e.textContent ?? '').trim()),
      roles: [...document.querySelectorAll('.role')].map(e => String(e.textContent ?? '').trim()),
      counts: [...document.querySelectorAll('.table__count')].map(e => String(e.textContent ?? '').trim()),
      statuses: [...document.querySelectorAll('.status')].map(e => String(e.textContent ?? '').trim()),
      disabledButtons: [...document.querySelectorAll('.table__actions .el-button')].filter(b => b.disabled).map(b => String(b.textContent ?? '').trim()),
      myMarkers: document.querySelectorAll('.me').length,
      hasPasswordColumn: document.body.textContent.includes('password'),
    })`),
  )

const usr = await usersSnapshot()
console.log(JSON.stringify(usr))

check('切到用户管理模式', usr.activeMode === '用户管理', usr.activeMode)
check(
  '表头是契约 4.3 的字段',
  usr.headers.includes('用户名') && usr.headers.includes('角色') && usr.headers.includes('内容数'),
  usr.headers.join('/'),
)
check('用户列表渲染了全部用户（用户表只有 11 个账号，默认页大小 10 装得下）', usr.rows >= 10, `实际 ${usr.rows}`)
check('用户名已渲染', usr.usernames.every((u) => u.length > 0), usr.usernames.join('/'))
check('角色列同时出现管理员与用户', usr.roles.includes('管理员') && usr.roles.includes('用户'), usr.roles.join('/'))
check('⚠️ 页面上不出现 password 字样（不得返回密码）', usr.hasPasswordColumn === false)
check('当前登录的管理员带「我」标记', usr.myMarkers === 1, `实际 ${usr.myMarkers}`)
check(
  '内容数不是全 0（由内容数据推导，不是写死的）',
  usr.counts.some((c) => c !== '0'),
  usr.counts.join(','),
)

/* ---------- 不能禁用自己 / 不能禁用其他管理员 ---------- */
const selfButton = await evaluate(`(() => {
  const row = [...document.querySelectorAll('.table tbody tr')]
    .find(r => r.querySelector('.me'))
  if (!row) return 'NO_SELF_ROW'
  const btn = row.querySelector('.table__actions .el-button')
  return JSON.stringify({ text: btn.textContent.trim(), disabled: btn.disabled, title: btn.getAttribute('title') || '' })
})()`)
const self = JSON.parse(selfButton)
console.log('自己那一行:', selfButton)

check('自己那一行的按钮被禁用', self.disabled === true, JSON.stringify(self))
check('并说明原因（不能禁用自己）', self.title.includes('自己'), self.title)

const adminRows = await evaluate(`(() => {
  const rows = [...document.querySelectorAll('.table tbody tr')]
  const admins = rows.filter(r => r.querySelector('.role--admin'))
  return JSON.stringify(admins.map(r => ({
    nickname: r.querySelector('.table__nickname').textContent.trim(),
    disabled: r.querySelector('.table__actions .el-button').disabled,
    title: r.querySelector('.table__actions .el-button').getAttribute('title') || '',
  })))
})()`)
const admins = JSON.parse(adminRows)
console.log('管理员行:', adminRows)

check('列表里有管理员账号可验证这条规则', admins.length >= 1, `${admins.length} 个`)
check(
  '⚠️ 其他管理员的禁用按钮也被禁用（不能互相锁死）',
  admins.every((a) => a.disabled === true),
  JSON.stringify(admins),
)

/* ---------- 禁用 / 启用一个普通用户 ---------- */
console.log('\n--- 禁用与启用普通用户 ---')
const normalRowIndex = await evaluate(`(() => {
  const rows = [...document.querySelectorAll('.table tbody tr')]
  return rows.findIndex(r => !r.querySelector('.me') && !r.querySelector('.role--admin'))
})()`)
check('存在可禁用的普通用户', Number(normalRowIndex) >= 0, `行号 ${normalRowIndex}`)

const normalName = await evaluate(`document.querySelectorAll('.table__nickname')[${normalRowIndex}].textContent.trim()`)

await evaluate(`(() => {
  const row = [...document.querySelectorAll('.table tbody tr')][${normalRowIndex}]
  const btn = [...row.querySelectorAll('.table__actions .el-button')].find(b => b.textContent.trim() === '禁用')
  btn.click()
  return true
})()`)
await sleep(1000)
await evaluate(`(() => {
  const btn = [...document.querySelectorAll('.el-message-box__btns .el-button')].find(b => b.textContent.trim() === '禁用')
  if (btn) btn.click()
  return true
})()`)
await sleep(2200)

const afterDisable = await usersSnapshot()
const hasEnableButton = await evaluate(
  `[...document.querySelectorAll('.table__actions .el-button')].some(b => b.textContent.trim() === '启用')`,
)
console.log(JSON.stringify({ statuses: afterDisable.statuses, hasEnableButton }))

check(
  '禁用后该用户状态变为「已禁用」',
  afterDisable.statuses.filter((s) => s === '已禁用').length === 1,
  afterDisable.statuses.join(','),
)
check('已禁用用户的操作按钮变成「启用」', hasEnableButton === true)

// 按「已禁用」筛选
await clickByText('.chip', '已禁用')
const disabledOnly = await usersSnapshot()
check('按「已禁用」筛选后只剩 1 条', disabledOnly.rows === 1, `实际 ${disabledOnly.rows}`)
check('筛出来的就是刚禁用的那个人', disabledOnly.nicknames[0] === normalName, `${disabledOnly.nicknames[0]} vs ${normalName}`)

// 再启用回来
await evaluate(`(() => {
  const btn = [...document.querySelectorAll('.table__actions .el-button')].find(b => b.textContent.trim() === '启用')
  btn.click()
  return true
})()`)
await sleep(2000)
await clickByText('.chip', '全部')
const afterEnable = await usersSnapshot()
check(
  '启用后没有「已禁用」的用户了',
  afterEnable.statuses.every((s) => s === '正常'),
  afterEnable.statuses.join(','),
)

/* ---------- 搜索 ---------- */
console.log('\n--- 用户搜索 ---')
await evaluate(`(() => {
  const input = document.querySelector('.search')
  const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set
  setter.call(input, '阿林')
  input.dispatchEvent(new Event('input', { bubbles: true }))
  return true
})()`)
await sleep(500)
await evaluate(`document.querySelector('.filters__search button').click()`)
await sleep(1600)
const searched = await usersSnapshot()
check('按昵称搜索后只剩 1 条', searched.rows === 1, `实际 ${searched.rows}`)
check('搜出来的正是「阿林」', searched.nicknames[0] === '阿林', searched.nicknames.join('/'))

// 换到审核模式再切回来，筛选条件应保留（两个模式各自记住自己的状态）
await clickByText('.mode', '内容审核')
await clickByText('.mode', '用户管理')
const keptFilters = await usersSnapshot()
check(
  '切走再切回来，搜索条件仍然保留（不是每次都重置）',
  keptFilters.rows === 1,
  `实际 ${keptFilters.rows}`,
)

/* ---------- 未登录访问后台 ---------- */
console.log('\n--- 未登录访问后台 ---')
await evaluate(`sessionStorage.removeItem('codemark.session')`)
await send('Page.navigate', { url: `${BASE}/admin` })
await sleep(2400)
const adminAnonPath = await evaluate(`location.pathname + location.search`)
check(
  '未登录访问 /admin 跳登录并带回跳地址',
  String(adminAnonPath).startsWith('/login') && String(adminAnonPath).includes('redirect'),
  String(adminAnonPath),
)

/* ============================================================
   搜索（契约 2.10）
   ============================================================ */

console.log('\n--- 搜索 ---')

// 搜索是公开页面，先退掉身份，顺带验证"未登录也能搜"
await evaluate(`sessionStorage.removeItem('codemark.session')`)
await send('Page.navigate', { url: `${BASE}/search` })
await sleep(2600)

const searchSnapshot = async () =>
  JSON.parse(
    await evaluate(`JSON.stringify({
      url: location.pathname + location.search,
      hasInput: !!document.querySelector('.search__input'),
      inputDisabled: (document.querySelector('.search__input')||{}).disabled ?? null,
      inputPlaceholder: String((document.querySelector('.search__input')||{}).placeholder ?? ''),
      submitDisabled: (document.querySelector('.search__form button')||{}).disabled ?? null,
      panelTitle: ${textOf('.search__panel .pending__title')},
      countText: ${textOf('.search__count')},
      keywordShown: ${textOf('.search__keyword')},
      articles: document.querySelectorAll('article').length,
      ids: [...document.querySelectorAll('.card__link')].map(a => a.getAttribute('href')),
      moreText: ${textOf('.feed__more')},
      headerSearchDisabled: (document.querySelector('.hdr__search input')||{}).disabled ?? null,
    })`),
  )

const s0 = await searchSnapshot()
console.log(JSON.stringify(s0))

check('搜索页可访问', s0.url === '/search', s0.url)
check('有搜索输入框', s0.hasInput === true)
check('未登录也能用搜索框（公开接口）', s0.inputDisabled === false, `disabled=${s0.inputDisabled}`)
check('输入为空时提交按钮禁用', s0.submitDisabled === true, `disabled=${s0.submitDisabled}`)
check(
  '还没搜过时显示引导而不是"没有结果"',
  s0.panelTitle.includes('搜点什么'),
  s0.panelTitle,
)
check('顶栏搜索框不再是禁用状态（接口已就绪）', s0.headerSearchDisabled === false, `disabled=${s0.headerSearchDisabled}`)

/* ---------- 顶栏搜索进入结果页 ---------- */
await evaluate(`(() => {
  const input = document.querySelector('.hdr__search input')
  const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set
  setter.call(input, 'Redis')
  input.dispatchEvent(new Event('input', { bubbles: true }))
  return true
})()`)
await sleep(600)
await evaluate(`(() => {
  const form = document.querySelector('.hdr__search')
  form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }))
  return true
})()`)
await sleep(2600)

const s1 = await searchSnapshot()
console.log(JSON.stringify({ url: s1.url, count: s1.countText, keyword: s1.keywordShown, articles: s1.articles }))

check('从顶栏搜索跳到 /search 并带上关键词', s1.url.includes('keyword=Redis'), s1.url)
check('结果页回显关键词', s1.keywordShown === 'Redis', s1.keywordShown)
check('有结果条数统计', /条结果/.test(s1.countText), s1.countText)
check('渲染出结果卡片', s1.articles > 0, `实际 ${s1.articles} 条`)

// 结果必须都是已发布内容（搜索不能搜出待审核内容）
const allIdsArePublished = await evaluate(`(async () => {
  const hrefs = [...document.querySelectorAll('.card__link')].map(a => a.getAttribute('href'))
  return JSON.stringify(hrefs)
})()`)
check('结果是内容详情链接', /\/content\/\d{19}/.test(String(allIdsArePublished)), String(allIdsArePublished).slice(0, 60))

/* ---------- 直接改地址栏搜索（可分享的搜索状态） ---------- */
await send('Page.navigate', { url: `${BASE}/search?keyword=Docker` })
await sleep(2600)
const s2 = await searchSnapshot()
check(
  '直接访问带关键词的 URL 也能搜（搜索状态可分享）',
  s2.keywordShown === 'Docker' && s2.articles > 0,
  `${s2.keywordShown} / ${s2.articles} 条`,
)
check(
  '输入框同步为 URL 里的关键词',
  (await evaluate(`document.querySelector('.search__input').value`)) === 'Docker',
)

/* ---------- 正文关键词也能搜到（契约写了"匹配标题与正文"） ---------- */
await send('Page.navigate', {
  url: `${BASE}/search?keyword=${encodeURIComponent('再把变量一个个剥离出来')}`,
})
await sleep(2600)
const s3 = await searchSnapshot()
check(
  '能搜到只在正文里出现的短语',
  s3.articles > 0,
  `${s3.articles} 条`,
)
check(
  '这些结果的标题里不含该短语（证明匹配的是正文）',
  (await evaluate(
    `[...document.querySelectorAll('.card__link')].every(a => !a.textContent.includes('再把变量一个个剥离出来'))`,
  )) === true,
)

/* ---------- 搜不到时的空态 ---------- */
await send('Page.navigate', {
  url: `${BASE}/search?keyword=${encodeURIComponent('这个词一定不存在zzzq')}`,
})
await sleep(2600)
const s4 = await searchSnapshot()
check('搜不到时显示空态而不是错误', s4.panelTitle.includes('没有找到'), s4.panelTitle)
check('搜不到时没有渲染任何卡片', s4.articles === 0, `实际 ${s4.articles}`)
check('搜不到时统计显示 0 条', s4.countText.includes('0'), s4.countText)

/* ============================================================
   个人主页（契约 1.6 / 1.9）
   ============================================================ */

console.log('\n--- 个人主页 ---')

const AUTHOR_ID_LIN = '1910000000000000001'

const profileSnapshot = async () =>
  JSON.parse(
    await evaluate(`JSON.stringify({
      url: location.pathname,
      name: ${textOf('.profile__name')},
      meMark: ${textOf('.profile__me')},
      stats: [...document.querySelectorAll('.profile__stat')].map(e => e.textContent.trim()),
      tabs: [...document.querySelectorAll('.ptab')].map(e => String(e.textContent ?? '').trim()),
      activeTab: ${textOf('.ptab--on')},
      articles: document.querySelectorAll('article').length,
      countText: ${textOf('.profile__count')},
      panelTitle: ${textOf('.profile__panel .pending__title')},
      avatarText: ${textOf('.profile__avatar')},
    })`),
  )

/* ---------- 别人的主页（匿名访问） ---------- */
await send('Page.navigate', { url: `${BASE}/user/${AUTHOR_ID_LIN}` })
await sleep(2600)

const p0 = await profileSnapshot()
console.log(JSON.stringify(p0))

check('匿名也能看别人的主页（公开页面）', p0.url === `/user/${AUTHOR_ID_LIN}`, p0.url)
check('昵称已渲染', p0.name.length > 0, p0.name)
check('没有「我」标记（这是别人的主页）', p0.meMark === '', `"${p0.meMark}"`)
check('有发布数与获赞数统计', p0.stats.length >= 2, p0.stats.join(' / '))
check('别人的主页只显示一个只读标签「已发布」', p0.tabs.join('/') === '已发布', p0.tabs.join('/'))
check('渲染出该用户的已发布内容', p0.articles > 0, `实际 ${p0.articles} 条`)
check(
  '统计里的发布数与列表条数一致（同一口径）',
  p0.stats[0].replace(/\D/g, '') === String(p0.articles),
  `统计 ${p0.stats[0]} vs 列表 ${p0.articles}`,
)

/* ---------- 从内容卡片点作者名进主页 ---------- */
await send('Page.navigate', { url: `${BASE}/` })
await sleep(2800)
await evaluate(`document.querySelector('.card__author').click()`)
await sleep(2400)
const fromCard = await evaluate(`location.pathname`)
check(
  '点内容卡片里的作者名能进他的主页',
  /^\/user\/\d{19}$/.test(String(fromCard)),
  String(fromCard),
)

/* ---------- 不存在的用户 ---------- */
await send('Page.navigate', { url: `${BASE}/user/1999999999999999999` })
await sleep(2400)
const missingUser = await evaluate(`JSON.stringify({
  title: ${textOf('.pending__title')},
})`)
const mu = JSON.parse(missingUser)
check('不存在的用户显示友好空态（而不是崩溃）', mu.title.length > 0, mu.title)

/* ---------- 自己的主页：能看见审核中的内容 ---------- */
console.log('\n--- 自己的主页 ---')
await login('1910000000000000006') // 郑小明：有一条待审核投稿
await send('Page.navigate', { url: `${BASE}/user/1910000000000000006` })
await sleep(2800)

const p1 = await profileSnapshot()
console.log(JSON.stringify(p1))

check('自己的主页带「我」标记', p1.meMark === '我', `"${p1.meMark}"`)
check(
  '自己主页有三个分页签（已发布 / 审核中 / 已下架）',
  p1.tabs.join('/') === '已发布/审核中/已下架',
  p1.tabs.join('/'),
)
check('默认停在「已发布」', p1.activeTab === '已发布', p1.activeTab)

/* 切到「审核中」应能看到自己的待审核投稿 */
await clickByText('.ptab', '审核中')
const p2 = await profileSnapshot()
console.log(JSON.stringify({ activeTab: p2.activeTab, articles: p2.articles }))

check('切到「审核中」有内容（作者能看见自己的待审核投稿）', p2.articles > 0, `实际 ${p2.articles} 条`)
check(
  '审核中的标题是那条待审核投稿',
  (await evaluate(`String((document.querySelector('.card__link')||{}).textContent ?? '')`)).includes(
    'Vue3 项目',
  ),
  await evaluate(`String((document.querySelector('.card__link')||{}).textContent ?? '')`),
)

await clickByText('.ptab', '已下架')
const p3 = await profileSnapshot()
check(
  '切到「已下架」时该用户没有下架内容 → 显示空态',
  p3.articles === 0 && p3.panelTitle.length > 0,
  `${p3.articles} 条 / ${p3.panelTitle}`,
)

/* ---------- 别人的主页看不到待审核内容（越权防护） ---------- */
console.log('\n--- 越权防护：别人的主页看不到未发布内容 ---')
await login('1910000000000000001') // 换成阿林，去看郑小明的主页
await send('Page.navigate', { url: `${BASE}/user/1910000000000000006` })
await sleep(2800)

const p4 = await profileSnapshot()
check('换人后不再显示「我」标记', p4.meMark === '', `"${p4.meMark}"`)
check('别人的主页只有「已发布」一个标签', p4.tabs.join('/') === '已发布', p4.tabs.join('/'))

// 直接调接口尝试越权：带别人的 userId + status=0
const escalate = await evaluate(`(async () => {
  const token = JSON.parse(sessionStorage.getItem('codemark.session')).auth.token
  const r = await fetch('/api/user/contents?userId=1910000000000000006&status=0&size=50', {
    headers: { Authorization: 'Bearer ' + token },
  })
  const body = await r.json()
  return JSON.stringify({
    status: r.status,
    total: body.data.total,
    statuses: [...new Set(body.data.records.map(c => c.status))],
  })
})()`)
const esc = JSON.parse(escalate)
console.log('越权尝试:', escalate)

check(
  '⚠️ 带别人的 userId + status=0 拿不到他的待审核内容',
  !esc.statuses.includes(0),
  `返回的状态集合 ${JSON.stringify(esc.statuses)}`,
)
check(
  '越权尝试返回的仍是他已发布的那条（口径被强制为 status=1）',
  esc.statuses.every((s) => s === 1),
  JSON.stringify(esc.statuses),
)

/* ---------- 自己的主页能看到待审核，作为对照 ---------- */
const ownPending = await evaluate(`(async () => {
  const token = JSON.parse(sessionStorage.getItem('codemark.session')).auth.token
  const r = await fetch('/api/user/contents?status=0&size=50', {
    headers: { Authorization: 'Bearer ' + token },
  })
  const body = await r.json()
  return JSON.stringify({ total: body.data.total })
})()`)
const own = JSON.parse(ownPending)
check(
  '（对照）不传 userId 时能拿到自己的待审核内容',
  own.total === 0,
  `阿林没有待审核内容，实际 ${own.total}`,
)

/* ---------- 截图 ---------- */
const shotResponse = await send('Page.captureScreenshot', {
  format: 'png',
  captureBeyondViewport: true,
})
const shotData = shotResponse?.result?.data
if (typeof shotData !== 'string' || shotData.length === 0) {
  console.error('截图失败，原始响应:', JSON.stringify(shotResponse).slice(0, 500))
} else {
  mkdirSync(dirname(OUT_PNG) || '.', { recursive: true })
  writeFileSync(OUT_PNG, Buffer.from(shotData, 'base64'))
}

/* ---------- 汇总 ---------- */
console.log('\n================ 汇总 ================')
const failed = results.filter((r) => !r.pass)
console.log(`通过 ${results.length - failed.length} / ${results.length}`)
if (failed.length) {
  console.log('失败项:')
  failed.forEach((f) => console.log('  - ' + f.name + (f.detail ? ' — ' + f.detail : '')))
}
console.log(`\n控制台错误 (${consoleErrors.length}):`)
consoleErrors.slice(0, 10).forEach((e) => console.log('  ' + e))
console.log(`页面异常 (${pageErrors.length}):`)
pageErrors.slice(0, 10).forEach((e) => console.log('  ' + e))
if (typeof shotData === 'string') console.log(`\n截图: ${OUT_PNG}`)

ws.close()
cleanup()
process.exit(failed.length || consoleErrors.length || pageErrors.length ? 1 : 0)
