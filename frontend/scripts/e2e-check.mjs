/**
 * React 版端到端验证脚本
 * ------------------------------------------------------------
 * 从 Vue 版 `frontend/scripts/e2e-check.mjs` 移植。三处关键改动：
 *
 * 1. **选择器按 React 组件重写**
 *    Vue 的 `.card__link` / `.table__link` / `.hdr__bell` 在 React 里
 *    分别对应 `.cc__link` / `.admin-link` / 左侧导航的 `.rail__item`。
 *    选择器与实现耦合，改组件时必须同步改这里 —— 否则表现是
 *    「页面上看得见，脚本说找不到」。
 *
 * 2. **数据基线全部从真接口取**
 *    Vue 版曾把「2 条待审核 / 11 个用户 / 7 条未读」写死在断言里，
 *    后来真后端数据一漂移就整片变红。这些数字不是规则，是当时的快照。
 *    这里所有「应该是多少」都问接口，脚本只验证「页面与接口说的是同一件事」。
 *
 * 3. **需要多少数据就自己造，不依赖种子**
 *    通知中心需要「10 条 + 7 未读」这种可控形状，而真库里没有现成数据。
 *    脚本先用接口注册一个临时用户、发 10 条待审核内容，再用管理员接口
 *    逐条驳回（驳回会产生系统通知），最后标记 3 条已读 —— 于是
 *    10 条 / 7 未读是**这一轮确定造出来的**，而不是碰巧存在的。
 *    跑完会尽力用作者 token 逻辑删除这些内容。⚠️ 当前后端 DELETE 内容接口
 *    会返回 500，删不掉时这些夹具会留在库里（后端问题，不影响断言）。
 *
 * 用法：
 *   1) 先启动 dev server：`pnpm dev`（默认 5173，直连真网关 8080）
 *   2) `pnpm e2e` 或 `node scripts/e2e-check.mjs [url] [out.png]`
 *
 * 环境变量：
 *   E2E_API_BASE  接口基址，默认 http://127.0.0.1:8080/api
 *                 页面里的请求仍走 Vite 代理；这里只是给脚本造数据/取基线用。
 */

import { spawn } from 'node:child_process'
import { writeFileSync, mkdirSync, existsSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { tmpdir } from 'node:os'
import { setTimeout as sleep } from 'node:timers/promises'

const URL_TO_CHECK = process.argv[2] ?? 'http://127.0.0.1:5173/'
const OUT_PNG = process.argv[3] ?? 'e2e-react.png'
const PORT = 9222

/** 去掉末尾斜杠的基址，拼接各页路径时用 */
const BASE = URL_TO_CHECK.replace(/\/$/, '')

/** 造数据与取基线走真网关。页面内的请求由 Vite 代理，不受这里影响 */
const API_BASE = process.env.E2E_API_BASE ?? 'http://127.0.0.1:8080/api'

/** 统一的测试账号密码。种子账号统一为 seed_<userId 后 6 位> */
const PASSWORD = 'Test123456'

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
 * 放项目内时 Vite 的文件监听器会去 watch Chrome 独占锁定的缓存文件，
 * 直接抛 EBUSY 把 dev server 搞崩。
 */
const PROFILE_DIR = join(tmpdir(), 'codemark-e2e-react-profile')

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
      if (msg.error) {
        reject(new Error(`${method} 失败: ${JSON.stringify(msg.error)}`))
        return
      }
      resolve(msg)
    })
  })
}

/**
 * 在页面里执行表达式并取回值。
 *
 * ⚠️ 必须显式报告页面内异常：否则调用方拿到 undefined，
 * 错误会以「某字段莫名是 undefined」的形式跑到很远的地方才炸。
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

/** 轮询页面表达式直到为真；用于等异步渲染，而不是拍脑袋 sleep */
async function waitFor(expression, timeout = 10000, interval = 250) {
  const deadline = Date.now() + timeout
  while (Date.now() < deadline) {
    const value = await evaluate(expression)
    if (value) return value
    await sleep(interval)
  }
  return null
}

/** 取元素文本；元素不存在时返回空串（不要直接 .trim()，否则会抛） */
const textOf = (selector) =>
  `String((document.querySelector(${JSON.stringify(selector)})||{}).textContent ?? '').trim()`

/**
 * 按文字点击按钮。
 * 比较前去掉全部空白：标签按钮的文案是「名字 + 计数」拼出来的，
 * textContent 里常带换行，精确比永远不等。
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

/** 点击后台模式标签：标签文案带数量（“用户管理223”），不能用精确匹配 */
const clickMode = async (label) => {
  const ok = await evaluate(`(() => {
    const norm = (s) => String(s ?? '').replace(/\\s+/g, '')
    const nodes = [...document.querySelectorAll('.admin-mode')]
    const target = nodes.find((n) => norm(n.textContent).startsWith(${JSON.stringify(label)}))
    if (!target) return false
    target.click()
    return true
  })()`)
  if (!ok) throw new Error(`找不到模式标签: ${label}`)
  await sleep(1000)
}

/** 原生 setter 写值 + input 事件：React 的受控组件只认这套 */
const setValue = async (selector, value, kind = 'input') => {
  const proto = kind === 'textarea' ? 'HTMLTextAreaElement' : 'HTMLInputElement'
  return evaluate(`(() => {
    const el = document.querySelector(${JSON.stringify(selector)})
    if (!el) return false
    const setter = Object.getOwnPropertyDescriptor(window.${proto}.prototype, 'value').set
    setter.call(el, ${JSON.stringify(value)})
    el.dispatchEvent(new Event('input', { bubbles: true }))
    return true
  })()`)
}

const results = []
function check(name, condition, detail = '') {
  results.push({ name, pass: Boolean(condition), detail })
  console.log(`${condition ? 'PASS' : 'FAIL'}  ${name}${detail ? ' — ' + detail : ''}`)
}

/* ============================================================
   接口工具（Node 侧）：造数据、取基线、清理
   ============================================================ */

async function api(path, { method = 'GET', token, body } = {}) {
  const res = await fetch(`${API_BASE}${path}`, {
    method,
    headers: {
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(body ? { 'Content-Type': 'application/json' } : {}),
    },
    body: body ? JSON.stringify(body) : undefined,
  })
  const text = await res.text()
  let json = null
  try {
    json = text ? JSON.parse(text) : null
  } catch {
    /* 留原样排查 */
  }
  if (!json || json.code !== 200) {
    throw new Error(`接口失败 ${method} ${path}: ${res.status} ${String(text).slice(0, 200)}`)
  }
  return json.data
}

/** 数字 id → 种子账号的用户名（seed_<后 6 位>） */
function usernameOf(user) {
  return /^\d{15,}$/.test(String(user)) ? `seed_${String(user).slice(-6)}` : String(user)
}

async function loginApi(user = 'day14probe', password = PASSWORD) {
  return api('/user/login', {
    method: 'POST',
    body: { username: usernameOf(user), password },
  })
}

/** 页面注入会话：React 版持久化格式与 Vue 一致（{ auth: {...} }） */
async function login(user = 'day14probe', password = PASSWORD) {
  const data = await loginApi(user, password)
  await evaluate(`sessionStorage.setItem('codemark.session', ${JSON.stringify(
    JSON.stringify({
      auth: {
        token: data.token,
        userId: String(data.userId),
        nickname: data.nickname ?? '',
        profile: null,
        bootstrapping: false,
        bootstrapped: false,
      },
    }),
  )})`)
  return data
}

async function logout() {
  await evaluate(`sessionStorage.removeItem('codemark.session')`)
}

/** 发布一条待审核内容（接口直发，用于造夹具） */
async function publishPending(token, title, type = 1) {
  const data = await api('/content/contents', {
    method: 'POST',
    token,
    body: {
      title,
      type,
      contentText: 'E2E 自动化夹具。这条内容由端到端脚本创建，测试结束后会被逻辑删除。',
      tagIds: [],
    },
  })
  return data.id
}

async function deleteContent(token, id) {
  try {
    await api(`/content/contents/${id}`, { method: 'DELETE', token })
  } catch {
    /*
     * 清理失败不阻断验证：它只影响库的整洁，不影响断言。
     * ⚠️ 当前真后端的 DELETE /api/content/contents/{id} 会返回 500
     * （「系统异常」），所以夹具内容实际上清不掉 —— 每次跑都会在库里
     * 留下追加的测试内容。这是后端缺陷，不是脚本问题；端到端仍然全绿。
     */
  }
}

/** 轮询接口直到条件满足，避免「刚写完就读」的时序误报 */
async function waitApi(fn, predicate, timeout = 4000) {
  const deadline = Date.now() + timeout
  let last = null
  while (Date.now() < deadline) {
    last = await fn()
    if (predicate(last)) return last
    await sleep(300)
  }
  return last
}

/* ============================================================
   开始验证
   ============================================================ */

const stamp = Date.now().toString().slice(-8)

await send('Runtime.enable')
await send('Page.enable')
await send('Page.navigate', { url: URL_TO_CHECK })
await sleep(3200)

/* ==================================================================
   首页
   ================================================================== */

const homeSnapshot = async () =>
  JSON.parse(
    await evaluate(`JSON.stringify({
      articles: document.querySelectorAll('article').length,
      ids: [...document.querySelectorAll('.cc__link')].map(a => a.getAttribute('href')),
      types: [...document.querySelectorAll('.cc__type')].map(e => e.textContent.trim()),
      tagButtons: document.querySelectorAll('.tag-chip').length,
      chips: document.querySelectorAll('.chip').length,
      pendingPanels: document.querySelectorAll('.pending').length,
      totalText: ${textOf('.feed__count')},
      moreText: ${textOf('.feed__more')},
      skeletons: document.querySelectorAll('.feed__skeleton').length,
      gridColumns: (() => {
        const el = document.querySelector('.feed-grid')
        if (!el) return 0
        return getComputedStyle(el).gridTemplateColumns.split(' ').filter(Boolean).length
      })(),
    })`),
  )

const BASELINE = {
  total: (await api('/content/contents?page=1&size=1')).total,
  tags: await api('/content/tags'),
  videos: (await api('/content/contents?page=1&size=1&type=2')).total,
  latest: (await api('/content/contents?page=1&size=1')).records[0]?.id ?? null,
}
const redisTag = BASELINE.tags.find((t) => t.tagName === 'Redis')
const REDIS_LABEL = redisTag ? `#${redisTag.tagName}${redisTag.contentCount}` : 'Redis'

const first = await homeSnapshot()
console.log('\n--- 首页首屏 ---')
console.log(JSON.stringify(first))
console.log('基线:', JSON.stringify({ ...BASELINE, tags: BASELINE.tags.length }))

check('首屏渲染 10 条（默认每页 10）', first.articles === 10, `实际 ${first.articles}`)
check(
  '标签数量与接口一致',
  first.tagButtons === BASELINE.tags.length,
  `页面 ${first.tagButtons} / 接口 ${BASELINE.tags.length}`,
)
check('工具栏有 5 个筛选片（排序 2 + 类型 3）', first.chips === 5, `实际 ${first.chips}`)
check('没有残留骨架屏/空态面板', first.pendingPanels === 0 && first.skeletons === 0)
check('首页内容流为 3 列（宽屏）', first.gridColumns === 3, `实际 ${first.gridColumns} 列`)
check(
  '总数与接口的 total 一致',
  first.totalText.includes(String(BASELINE.total)),
  `${first.totalText} / 接口 ${BASELINE.total}`,
)
check('出现"加载更多"按钮', first.moreText.includes('加载更多'), first.moreText)
check(
  '默认按最新排序：首条是接口返回的第一条',
  Boolean(BASELINE.latest) && first.ids[0]?.includes(String(BASELINE.latest)),
  `页面 ${first.ids[0]} / 接口 ${BASELINE.latest}`,
)
check(
  '每张卡都渲染出类型标签',
  first.types.length === first.articles && first.types.every((t) => t === '图文' || t === '视频'),
  first.types.join('/'),
)

/* ---------- 加载更多 ---------- */
console.log('\n--- 加载更多 ---')
await clickByText('.feed__more .btn', '加载更多')
const afterMore = await homeSnapshot()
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

/* ---------- 类型筛选 ---------- */
console.log('\n--- 类型筛选：视频 ---')
await clickByText('.chip', '视频')
const videos = await homeSnapshot()
check(
  '点击视频后结果全部为视频',
  videos.types.length > 0 && videos.types.every((t) => t === '视频'),
  videos.types.join('/'),
)
check(
  '视频总数与接口一致',
  Number(String(videos.totalText).replace(/\D/g, '')) === Number(BASELINE.videos),
  `${videos.totalText} / 接口 ${BASELINE.videos}`,
)
check('筛选后回到第 1 页（不超过 10 条）', videos.articles <= 10, `实际 ${videos.articles}`)

/* ---------- 最热排序 ---------- */
console.log('\n--- 排序：最热 ---')
await clickByText('.chip', '全部')
await clickByText('.chip', '最热')
const hot = await homeSnapshot()
check(
  '最热排序改变了首条（与最新不同）',
  hot.ids[0] !== first.ids[0],
  `最新首条 ${first.ids[0]} → 最热首条 ${hot.ids[0]}`,
)

/* ---------- 标签筛选 ---------- */
console.log('\n--- 标签筛选：Redis ---')
await clickByText('.chip', '最新')
await clickByText('.tag-chip', REDIS_LABEL)
const byTag = await homeSnapshot()
check(
  '标签筛选条数与标签上的计数一致',
  byTag.articles === Math.min(redisTag?.contentCount ?? 0, 10),
  `实际 ${byTag.articles} / 计数 ${redisTag?.contentCount}`,
)
check(
  '总数同步为筛选条数',
  byTag.totalText.includes(String(redisTag?.contentCount)),
  byTag.totalText,
)

console.log('\n--- 再次点击同一标签可取消筛选 ---')
await clickByText('.tag-chip', REDIS_LABEL)
const cancelled = await homeSnapshot()
check(
  '取消筛选后恢复全部',
  cancelled.totalText.includes(String(BASELINE.total)),
  cancelled.totalText,
)

/* ==================================================================
   详情页
   ================================================================== */

const ARTICLE_ID = '1920000000000000001'
const VIDEO_ID = '1920000000000000003'

console.log('\n--- 详情页：从列表点进去 ---')
await evaluate(`(() => {
  const link = document.querySelector('.cc__link')
  if (!link) return false
  link.click()
  return true
})()`)
await sleep(2000)
const clickedPath = await evaluate(`location.pathname`)
check('点卡片标题进入详情页', /^\/content\/\d{16,}$/.test(String(clickedPath)), String(clickedPath))

const detailSnapshot = async () =>
  JSON.parse(
    await evaluate(`JSON.stringify({
      url: location.pathname,
      title: ${textOf('.title-block__title')},
      type: ${textOf('.title-block__meta .chip-static')},
      author: ${textOf('.author-card__name')},
      tags: [...document.querySelectorAll('.title-block__tags li')].map(e => e.textContent.trim()),
      paragraphs: document.querySelectorAll('.prose p').length,
      codeBlocks: document.querySelectorAll('.prose pre').length,
      codeText: ${textOf('.prose pre code')},
      hasVideo: !!document.querySelector('.stage__player'),
      likeText: ${textOf('.act--like')},
      likeOn: !!document.querySelector('.act--like.is-on'),
      likePressed: (document.querySelector('.act--like')||{}).getAttribute?.('aria-pressed') || '',
      commentsState: ${textOf('.cs__state')},
      backLink: !!document.querySelector('.detail__back'),
    })`),
  )

await send('Page.navigate', { url: `${BASE}/content/${ARTICLE_ID}` })
await sleep(2600)
const detail = await detailSnapshot()
console.log(JSON.stringify(detail))

check('URL 变成 /content/{id}', /^\/content\/\d{16,}$/.test(detail.url), detail.url)
check('标题渲染（非空）', detail.title.length > 0, detail.title.slice(0, 24))
check('类型标记为图文', detail.type === '图文', detail.type)
check('作者渲染', detail.author.length > 0, detail.author)
check('标签渲染', detail.tags.length > 0, detail.tags.join('/'))
check('正文段落渲染', detail.paragraphs > 0, `${detail.paragraphs} 段`)
check('代码块被单独切出来（不是混在正文里）', detail.codeBlocks === 1, `${detail.codeBlocks} 块`)
check('代码块内容非空', detail.codeText.length > 0)
check('图文不渲染视频播放器', detail.hasVideo === false)
check('有点赞按钮', detail.likeText.length > 0, detail.likeText)
check('有返回内容流入口', detail.backLink)

/* ---------- 未登录点赞 → 跳登录 ---------- */
console.log('\n--- 未登录点赞应引导登录 ---')
await logout()
await send('Page.navigate', { url: `${BASE}/content/${ARTICLE_ID}` })
await sleep(2200)
await evaluate(`document.querySelector('.act--like').click()`)
await sleep(1200)
const afterGuard = await evaluate(`location.pathname + location.search`)
check(
  '未登录点赞跳转到登录页并带上回跳地址',
  String(afterGuard).startsWith('/login') && String(afterGuard).includes('redirect'),
  String(afterGuard),
)

/* ---------- 已登录点赞：乐观更新 + 服务端校准 ---------- */
console.log('\n--- 已登录点赞 ---')
const probe = await loginApi('day14probe')
// 先通过接口把这条内容的点赞清掉，保证每次运行都从「未点赞」起步
await api(`/interaction/likes/${ARTICLE_ID}`, {
  method: 'DELETE',
  token: probe.token,
}).catch(() => undefined)
await login('day14probe')
await send('Page.navigate', { url: `${BASE}/content/${ARTICLE_ID}` })
await sleep(2600)

const beforeLike = await detailSnapshot()
check(
  '已登录时点赞按钮为未点赞态',
  beforeLike.likePressed === 'false',
  `aria-pressed=${beforeLike.likePressed}`,
)

const countOf = (text) => Number(String(text).replace(/[^\d]/g, ''))
const beforeCount = countOf(beforeLike.likeText)

await evaluate(`document.querySelector('.act--like').click()`)
await sleep(1500)
const afterLike = await detailSnapshot()

check('点赞后按钮进入已点赞态', afterLike.likeOn === true)
check('aria-pressed 同步为 true', afterLike.likePressed === 'true', afterLike.likePressed)
/*
 * ⚠️ 这里不断言严格的「+1」。
 *
 * 真后端的点赞数走「点赞行 → Kafka → 计数器 flush → DB → 详情缓存失效」
 * 的异步链路，接口返回时计数器可能还没合并（实测 1.5 秒后仍是旧值）。
 * 这是后端链路，不是前端渲染的问题；前端该守住的是「乐观更新后以服务端
 * 返回值为准，数字不倒退」。严格 +1 留给后端集成测试。
 */
check(
  '点赞后的数字不倒退（异步计数器最多 +1）',
  countOf(afterLike.likeText) - beforeCount >= 0 &&
    countOf(afterLike.likeText) - beforeCount <= 1,
  `${beforeCount} → ${countOf(afterLike.likeText)}`,
)

console.log('\n--- 取消点赞 ---')
await evaluate(`document.querySelector('.act--like').click()`)
await sleep(1500)
const afterUnlike = await detailSnapshot()
check('取消后回到未点赞态', afterUnlike.likeOn === false)
check('aria-pressed 同步为 false', afterUnlike.likePressed === 'false', afterUnlike.likePressed)
check(
  '取消后的数字不高于点赞时（异步计数器最多 -1）',
  countOf(afterLike.likeText) - countOf(afterUnlike.likeText) >= 0 &&
    countOf(afterLike.likeText) - countOf(afterUnlike.likeText) <= 1,
  `${countOf(afterLike.likeText)} → ${countOf(afterUnlike.likeText)}`,
)

/* ==================================================================
   视频详情与弹幕
   ================================================================== */

console.log('\n--- 视频详情页 ---')
/*
 * 先通过接口把详情预热一遍（带同一个用户的 token）。
 * ⚠️ 必须带 token：详情缓存是按「用户视角」存的（liked 是个性化字段），
 * 匿名预热与登录态读的不是同一份缓存，冷启动那次仍会去读远端 Redis，
 * 页面停在骨架屏上十几秒 —— 那会把「缓存慢」误判成「播放器坏」。
 */
await api(`/content/contents/${VIDEO_ID}`, { token: probe.token })
await send('Page.navigate', { url: `${BASE}/content/${VIDEO_ID}` })
// ⚠️ 等播放器真的就绪再断言：video.js 要先拉到 metadata 才会挂出 .stage__player。
// 固定 sleep 3 秒在慢机器上会拍到「详情已渲染、播放器还没挂」的中间态。
/*
 * ⚠️ 等待条件不能用「发送按钮可用」判断播放器就绪：
 * 那个按钮在**输入框为空时本来就禁用**，与 playerReady 无关 ——
 * 用它当代理信号会让这条等待永远超时（实测卡了 20 秒）。
 * 正确的信号是：video 元素存在、readyState ≥ 1（HAVE_METADATA）、
 * 并且弹幕输入框（只受 playerReady 控制）不再 disabled。
 */
const PLAYER_READY_EXPR = `(() => {
  const v = document.querySelector('.stage__player video')
  const input = document.querySelector('.send__input')
  return !!v && v.readyState >= 1 && !!input && !input.disabled
})()`

await waitFor(PLAYER_READY_EXPR, 20000)
const playerReadyOnFirstPaint = await evaluate(PLAYER_READY_EXPR)
if (!playerReadyOnFirstPaint) {
  console.log(
    '播放器就绪诊断:',
    await evaluate(`JSON.stringify({
      player: !!document.querySelector('.stage__player'),
      video: !!document.querySelector('.stage__player video'),
      readyState: (document.querySelector('.stage__player video')||{}).readyState ?? null,
      failed: ${textOf('.stage__failed')},
      buffering: ${textOf('.stage__buffering')},
      inputDisabled: (document.querySelector('.send__input')||{}).disabled ?? null,
      title: ${textOf('.title-block__title')},
      skeleton: !!document.querySelector('.detail-skeleton'),
      stage: !!document.querySelector('.stage'),
    })`),
  )
}
check('播放器在超时前就绪', playerReadyOnFirstPaint === true)
await sleep(600)

const videoDetail = await detailSnapshot()
check('视频详情渲染播放器', videoDetail.hasVideo === true)
check('视频类型标记为视频', videoDetail.type === '视频', videoDetail.type)

const danmakuSnapshot = async () =>
  JSON.parse(
    await evaluate(`JSON.stringify({
      layerExists: !!document.querySelector('.stage__danmaku'),
      onScreen: document.querySelectorAll('.danmaku__item').length,
      onScreenTexts: [...document.querySelectorAll('.danmaku__item')].map(e => e.textContent),
      toggleText: ${textOf('.stage__toggle')},
      togglePressed: (document.querySelector('.stage__toggle')||{}).getAttribute?.('aria-pressed') || '',
      barText: ${textOf('.stage__meta')},
      sendInput: !!document.querySelector('.send__input'),
      sendPlaceholder: (document.querySelector('.send__input')||{}).placeholder || '',
      sendTime: ${textOf('.send__time')},
      sendDisabled: (document.querySelector('.send button[type="submit"]')||{}).disabled ?? null,
      playerReady: !(document.querySelector('.send button[type="submit"]')||{}).disabled,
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
check('弹幕列表已加载（数量合理）', dmTotalOf(dm0.barText) > 20, dm0.barText)
check('已登录时有发送弹幕输入框', dm0.sendInput === true)
check('空输入时发送按钮禁用', dm0.sendDisabled === true)

/**
 * 把播放位置拖到 18.25 秒（种子弹幕在这一带）。
 *
 * ⚠️ React 版 `.stage__player` 是 video.js 的外层 div，
 * 真正能赋 currentTime 的是里面的 `<video>` —— 直接给 div 赋值不会触发 seeked。
 */
await evaluate(`(() => {
  const v = document.querySelector('.stage__player video')
  if (!v) return false
  v.currentTime = 18.25
  return true
})()`)
// 等 seeked 补发：播放器把新时间段弹幕交给调度器需要几帧
await waitFor(`document.querySelectorAll('.danmaku__item').length > 0`, 6000)

const dmAfterSeek = await danmakuSnapshot()
console.log(JSON.stringify({ onScreen: dmAfterSeek.onScreen, texts: dmAfterSeek.onScreenTexts.slice(0, 6) }))

check(
  'seek 到有弹幕的时间点后，弹幕被渲染出来',
  dmAfterSeek.onScreen > 0,
  `${dmAfterSeek.onScreen} 条：${dmAfterSeek.onScreenTexts.slice(0, 6).join(' / ')}`,
)
check(
  '发送框显示的是当前播放时间（不是 00:00）',
  dmAfterSeek.sendTime.trim() !== '00:00' && dmAfterSeek.sendTime.trim().length > 0,
  dmAfterSeek.sendTime,
)

/* 关闭弹幕应清空屏幕上已有的弹幕 */
await clickByText('.stage__toggle', '弹幕开')
await sleep(600)
const dmOff = await danmakuSnapshot()
check('关闭弹幕后开关文案变为"弹幕关"', dmOff.toggleText.includes('弹幕关'), dmOff.toggleText)
check('关闭弹幕后清空屏幕上的弹幕', dmOff.onScreen === 0, `实际 ${dmOff.onScreen}`)
check('关闭弹幕后 aria-pressed 为 false', dmOff.togglePressed === 'false')
await clickByText('.stage__toggle', '弹幕关')
await sleep(600)

/* ---------- 发送弹幕 ---------- */
console.log('\n--- 发送弹幕（已登录） ---')
await login('day14probe')
await send('Page.navigate', { url: `${BASE}/content/${VIDEO_ID}` })
await sleep(3200)

const loggedInSnapshot = await danmakuSnapshot()
check(
  '已登录时提示可以发弹幕',
  loggedInSnapshot.sendPlaceholder.includes('发一条弹幕'),
  loggedInSnapshot.sendPlaceholder,
)

const totalBefore = dmTotalOf(loggedInSnapshot.barText)

await setValue('.send__input', 'E2E 发的测试弹幕')
await sleep(500)
await evaluate(`document.querySelector('.send button[type="submit"]').click()`)
await sleep(2000)

const afterSend = await danmakuSnapshot()
const totalAfter = dmTotalOf(afterSend.barText)

check('发送后弹幕总数 +1', totalAfter === totalBefore + 1, `${totalBefore} → ${totalAfter}`)
check(
  '刚发的弹幕立即出现在屏幕上',
  afterSend.onScreenTexts.some((t) => t.includes('E2E 发的测试弹幕')),
  afterSend.onScreenTexts.slice(0, 6).join(' / '),
)
check('发送后输入框被清空', (await evaluate(`document.querySelector('.send__input').value`)) === '')

/* 频率限制：同一播放时间点立刻再发一条应被拒绝（间隔按播放时间算，暂停时必然命中） */
await setValue('.send__input', '紧接着又发一条')
await sleep(400)
await evaluate(`document.querySelector('.send button[type="submit"]').click()`)
await sleep(1600)
const afterSecond = await danmakuSnapshot()
check(
  '3 秒内连续发送被频率限制拦住（总数不变）',
  dmTotalOf(afterSecond.barText) === totalAfter,
  `${totalAfter} → ${dmTotalOf(afterSecond.barText)}`,
)

/* ==================================================================
   评论区
   ================================================================== */

console.log('\n--- 评论区 ---')
await send('Page.navigate', { url: `${BASE}/content/${ARTICLE_ID}` })
await sleep(2800)

const commentSnapshot = async () =>
  JSON.parse(
    await evaluate(`JSON.stringify({
      sectionExists: !!document.querySelector('.cs'),
      countText: ${textOf('.cs__count')},
      rootCount: document.querySelectorAll('.cs__list > .cmt').length,
      replyCount: document.querySelectorAll('.cmt.is-reply').length,
      toggleButtons: [...document.querySelectorAll('.cmt__action.is-toggle')].map(e => e.textContent.trim()),
      firstAuthor: ${textOf('.cmt__author')},
      emptyText: ${textOf('.cs__state')},
      composeExists: !!document.querySelector('.cs__compose textarea'),
      composePlaceholder: (document.querySelector('.cs__compose textarea')||{}).placeholder || '',
      replyBoxExists: !!document.querySelector('.cs__reply'),
      replyBoxTarget: ${textOf('.cs__reply-name')},
      replyToMarks: [...document.querySelectorAll('.cmt__reply-to')].map(e => e.textContent.trim()),
      myBadges: document.querySelectorAll('.cmt__badge').length,
    })`),
  )

const cs0 = await commentSnapshot()
console.log(JSON.stringify(cs0))

check('评论区已渲染', cs0.sectionExists === true)
check('根评论已加载', cs0.rootCount > 0, `实际 ${cs0.rootCount}`)
check('评论区计数已渲染', Number(cs0.countText) >= cs0.rootCount, `计数 ${cs0.countText}`)
check('有"展开 N 条回复"按钮', cs0.toggleButtons.some((t) => t.includes('展开')), cs0.toggleButtons.join(' / '))
check('默认不展开回复（懒加载）', cs0.replyCount === 0, `实际 ${cs0.replyCount}`)
check('作者昵称已渲染', cs0.firstAuthor.length > 0, cs0.firstAuthor)
check('有评论输入框', cs0.composeExists === true)

console.log('\n--- 展开回复 ---')
/*
 * ⚠️ 展开**所有**有回复的讨论，而不是只点第一个。
 * 种子数据里各条根评论的回复形状并不统一：有的回复 replyUserId 为 null
 * （没有「→ @某人」标记），只有少数几条带目标。只点第一条时
 * 「回复上的标记已渲染」会稳定失败 —— 那测的是数据碰巧长什么样，
 * 而不是组件有没有把 replyUserId 渲染出来。
 */
const expandClicked = await evaluate(`(() => {
  const btns = [...document.querySelectorAll('.cmt__action.is-toggle')].filter(b => b.textContent.includes('展开'))
  if (!btns.length) return 0
  btns.forEach(b => b.click())
  return btns.length
})()`)
check('存在可展开的讨论', Number(expandClicked) > 0, `${expandClicked} 个`)
await waitFor(`document.querySelectorAll('.cmt.is-reply').length > 0`, 5000)
await sleep(400)

const csExpanded = await commentSnapshot()
check('展开后回复被渲染', csExpanded.replyCount > 0, `实际 ${csExpanded.replyCount}`)
check(
  '回复上的"→ @某人"标记已渲染（2 层结构的信息载体）',
  csExpanded.replyToMarks.length > 0,
  csExpanded.replyToMarks.join(' / '),
)
check(
  '展开后按钮文案变为"收起回复"',
  csExpanded.toggleButtons.some((t) => t.includes('收起')),
  csExpanded.toggleButtons.join(' / '),
)

await evaluate(`(() => {
  const btns = [...document.querySelectorAll('.cmt__action.is-toggle')].filter(b => b.textContent.includes('收起'))
  btns.forEach(b => b.click())
  return btns.length
})()`)
await sleep(600)
const csCollapsed = await commentSnapshot()
check('收起后回复从 DOM 移除', csCollapsed.replyCount === 0, `实际 ${csCollapsed.replyCount}`)

/* ---------- 未登录发表评论 ---------- */
console.log('\n--- 未登录发评论 ---')
await logout()
await send('Page.navigate', { url: `${BASE}/content/${ARTICLE_ID}` })
await sleep(2600)
await setValue('.cs__compose textarea', '未登录也想评论', 'textarea')
await sleep(400)
await evaluate(`(() => {
  const btn = document.querySelector('.cs__compose .cs__btn')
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
await login('day14probe')
await send('Page.navigate', { url: `${BASE}/content/${ARTICLE_ID}` })
await sleep(2800)
const beforePost = await commentSnapshot()

await setValue('.cs__compose textarea', 'E2E 自动化测试发的评论', 'textarea')
await sleep(400)
await evaluate(`document.querySelector('.cs__compose .cs__btn').click()`)
await sleep(2200)

const afterPost = await commentSnapshot()
check(
  '发表后根评论数 +1',
  afterPost.rootCount === beforePost.rootCount + 1,
  `${beforePost.rootCount} → ${afterPost.rootCount}`,
)
check(
  '新评论出现在列表最前面',
  (await evaluate(`String((document.querySelector('.cmt__text')||{}).textContent ?? '')`)).includes(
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
const beforeReply = await commentSnapshot()
await evaluate(`(() => {
  const rows = [...document.querySelectorAll('.cs__list > .cmt')]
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

await setValue('.cs__reply textarea', 'E2E 自动化测试发的回复', 'textarea')
await sleep(400)
await evaluate(`(() => {
  const btn = [...document.querySelectorAll('.cs__reply .cs__btn')].find(b => b.textContent.trim() === '回复')
  if (btn) btn.click()
  return true
})()`)
await sleep(2200)

const afterReply = await commentSnapshot()
check(
  '回复后根评论数不变（回复不新增根评论）',
  afterReply.rootCount === beforeReply.rootCount,
  `${beforeReply.rootCount} → ${afterReply.rootCount}`,
)
check('回复后自动展开该讨论', afterReply.replyCount > 0, `实际 ${afterReply.replyCount}`)
check(
  '回复内容已渲染',
  (await evaluate(
    `[...document.querySelectorAll('.cmt__text')].some(e => e.textContent.includes('E2E 自动化测试发的回复'))`,
  )) === true,
)
check('回复框已关闭', (await commentSnapshot()).replyBoxExists === false)

/* ---------- 回复的回复：不会出现第 3 层 ---------- */
console.log('\n--- 回复的回复：验证不会出现第 3 层 ---')
const depthMeasure = `(() => {
  const measure = (el) => {
    let max = 0
    el.querySelectorAll('.cmt').forEach(child => { max = Math.max(max, 1 + measure(child)) })
    return max
  }
  const roots = [...document.querySelectorAll('.cs__list > .cmt')]
  return Math.max(...roots.map(measure))
})()`

const depthBefore = await evaluate(depthMeasure)
check('评论区嵌套深度不超过 2 层', Number(depthBefore) <= 2, `实际最大嵌套 ${depthBefore} 层`)

const clickedReplyOfReply = await evaluate(`(() => {
  const reply = document.querySelector('.cmt.is-reply')
  if (!reply) return false
  const btn = [...reply.querySelectorAll('.cmt__action')].find(b => b.textContent.trim() === '回复')
  if (!btn) return false
  btn.click()
  return true
})()`)

if (clickedReplyOfReply) {
  await sleep(900)
  await setValue('.cs__reply textarea', 'E2E 第三层尝试', 'textarea')
  await sleep(400)
  await evaluate(`(() => {
    const btn = [...document.querySelectorAll('.cs__reply .cs__btn')].find(b => b.textContent.trim() === '回复')
    if (btn) btn.click()
    return true
  })()`)
  await sleep(2200)
  const depthAfter = await evaluate(depthMeasure)
  check(
    '回复"回复"之后嵌套深度仍不超过 2 层（归一到根评论）',
    Number(depthAfter) <= 2,
    `实际最大嵌套 ${depthAfter} 层`,
  )
}

/* ---------- 删除评论 ---------- */
console.log('\n--- 删除评论 ---')
const beforeDelete = await commentSnapshot()
const deleteResponse = await evaluate(`(() => {
  const rows = [...document.querySelectorAll('.cs__list > .cmt')]
  const mine = rows.find(r => r.querySelector('.cmt__badge'))
  if (!mine) return 'NO_OWN_COMMENT'
  const btn = [...mine.querySelectorAll('.cmt__action')].find(b => b.textContent.trim() === '删除')
  if (!btn) return 'NO_DELETE_BUTTON'
  btn.click()
  return 'CLICKED'
})()`)
await sleep(700)
// React 版确认框是自实现的 ConfirmDialog，不是 Element Plus 的 el-message-box
const confirmDialogs = await evaluate(`[...document.querySelectorAll('.dlg__btn')].map(b => b.textContent.trim()).join('|')`)
if (confirmDialogs.includes('删除')) {
  await evaluate(`(() => {
    const btn = [...document.querySelectorAll('.dlg__btn')].find(b => b.textContent.trim() === '删除')
    btn.click()
    return true
  })()`)
}
await sleep(2000)

const afterDelete = await commentSnapshot()
console.log('删除操作:', deleteResponse, '确认框按钮:', confirmDialogs)
check(
  '删除后根评论数恢复',
  afterDelete.rootCount === beforeDelete.rootCount - 1,
  `${beforeDelete.rootCount} → ${afterDelete.rootCount}`,
)

/* ---------- 不存在的内容 ---------- */
console.log('\n--- 不存在的内容 ---')
await send('Page.navigate', { url: `${BASE}/content/1999999999999999999` })
await sleep(2200)
const missing = await evaluate(textOf('.pending__title'))
check('不存在的 id 显示友好空态而不是崩溃', String(missing).length > 0, String(missing))

/* ==================================================================
   发布页
   ================================================================== */

console.log('\n--- 发布页 ---')
await login('day14probe')
await send('Page.navigate', { url: `${BASE}/publish` })
await sleep(2600)

const publishSnapshot = async () =>
  JSON.parse(
    await evaluate(`JSON.stringify({
      url: location.pathname,
      heading: ${textOf('.page-head__title')},
      segments: [...document.querySelectorAll('.seg__btn')].map(e => e.textContent.trim()),
      activeSegment: ${textOf('.seg__btn.is-on')},
      tagButtons: document.querySelectorAll('.tagsel .tag-chip').length,
      pickers: document.querySelectorAll('.picker').length,
      submitDisabled: (document.querySelector('.pub-actions button')||{}).disabled ?? null,
      submitText: ${textOf('.pub-actions button')},
      videoPicker: [...document.querySelectorAll('.picker__label')].some(e => e.textContent.includes('选择视频文件')),
      errorText: ${textOf('.publish__error')},
      doneTitle: ${textOf('.done__title')},
      doneDetail: ${textOf('.done__detail')},
      doneId: ${textOf('.done__id')},
      hasSideNote: !!document.querySelector('.publish-side .side-note'),
    })`),
  )

const tagCount = BASELINE.tags.length
const publishTitle = `E2E 测试：自动化验证提交 ${stamp}`
const pub = await publishSnapshot()
console.log(JSON.stringify(pub))

check('发布页可访问（已登录）', pub.url === '/publish', pub.url)
check('有两个内容类型分段', pub.segments.length === 2, pub.segments.join('/'))
check('默认选中图文', pub.activeSegment.includes('图文笔记'), pub.activeSegment)
check('标签可多选渲染', pub.tagButtons === tagCount, `实际 ${pub.tagButtons} / 接口 ${tagCount}`)
check('右侧栏不再出现「提交时携带」代码块', pub.hasSideNote === false)
check('默认只有封面一个上传区（图文不需要视频）', pub.pickers === 1, `实际 ${pub.pickers}`)
check('标题为空时提交按钮禁用', pub.submitDisabled === true, `disabled=${pub.submitDisabled}`)

/* 标题必填校验 */
await evaluate(`document.querySelector('.pub-actions button').click()`)
await sleep(600)
const stillHere = await publishSnapshot()
check('标题为空时点提交不会跳走', stillHere.doneTitle === '')

/* 切到视频类型 → 出现视频上传区 */
await clickByText('.seg__btn', '技术视频')
const videoMode = await publishSnapshot()
check('切到视频后出现视频上传区', videoMode.videoPicker === true)
check('视频模式下有两个上传区（视频 + 封面）', videoMode.pickers === 2, `实际 ${videoMode.pickers}`)
check('视频未上传时提交按钮禁用', videoMode.submitDisabled === true)

/* 切回图文，填标题后应可提交 */
await clickByText('.seg__btn', '图文笔记')
await setValue('.input--title', publishTitle)
await sleep(700)

const filled = await publishSnapshot()
check('填了标题后提交按钮可用', filled.submitDisabled === false, `disabled=${filled.submitDisabled}`)

/* 选两个标签 */
await evaluate(`(() => {
  const btns = [...document.querySelectorAll('.tagsel .tag-chip')].slice(0, 2)
  btns.forEach(b => b.click())
  return btns.length
})()`)
await sleep(500)

console.log('\n--- 提交发布 ---')
await evaluate(`document.querySelector('.pub-actions button').click()`)
await sleep(2200)

const submitted = await publishSnapshot()
console.log(JSON.stringify({ doneTitle: submitted.doneTitle, doneId: submitted.doneId }))
check('提交后进入成功页', submitted.doneTitle.includes('审核'), submitted.doneTitle)
check(
  '成功页说明「审核通过后才展示」而不是含糊的发布成功',
  submitted.doneDetail.includes('审核通过'),
  submitted.doneDetail.slice(0, 60),
)
check('成功页给出内容编号（用户可核对）', /\d{16,}/.test(submitted.doneId), submitted.doneId)

const publishedId = submitted.doneId

/* 待审核内容不应出现在公开列表 */
await send('Page.navigate', { url: `${BASE}/` })
await sleep(2800)
const afterPublish = await homeSnapshot()
check(
  '待审核内容不出现在公开列表（总数不变）',
  afterPublish.totalText.includes(String(BASELINE.total)),
  `${afterPublish.totalText} / 基线 ${BASELINE.total}`,
)
check(
  '公开列表首条仍是原来那条',
  Boolean(BASELINE.latest) && afterPublish.ids[0]?.includes(String(BASELINE.latest)),
  `页面 ${afterPublish.ids[0]} / 基线 ${BASELINE.latest}`,
)

/* 未登录不能进发布页 */
console.log('\n--- 未登录访问发布页应跳登录 ---')
await logout()
await send('Page.navigate', { url: `${BASE}/publish` })
await sleep(2400)
const publishGuardUrl = await evaluate(`location.pathname + location.search`)
check(
  '未登录访问 /publish 跳转到登录并带回跳地址',
  String(publishGuardUrl).startsWith('/login') && String(publishGuardUrl).includes('redirect'),
  String(publishGuardUrl),
)

/* ==================================================================
   通知中心 —— 用接口造一份可控夹具（10 条 / 3 条已读）
   ================================================================== */

console.log('\n--- 通知中心：准备夹具 ---')
const notifUser = `e2e_notif_${stamp}`
await api('/user/register', {
  method: 'POST',
  body: { username: notifUser, password: PASSWORD, nickname: 'E2E通知用户' },
})
const notifAccount = await loginApi(notifUser)
const adminAccount = await loginApi('1910000000000000010')

const fixtureIds = []
for (let i = 1; i <= 10; i++) {
  fixtureIds.push(await publishPending(notifAccount.token, `E2E 通知夹具 ${i} ${stamp}`))
}
for (const id of fixtureIds) {
  await api(`/admin/contents/${id}/review`, {
    method: 'PUT',
    token: adminAccount.token,
    body: { status: 2, reason: 'E2E 自动化驳回：内容不符合规范' },
  })
}

const notifList = await waitApi(
  () => api('/interaction/notifications?page=1&size=20', { token: notifAccount.token }),
  (data) => data.total >= 10,
)
const unreadBefore = await api('/interaction/notifications/unread-count', {
  token: notifAccount.token,
})
console.log(
  `夹具：内容 ${fixtureIds.length} 条，通知 ${notifList.total} 条，未读 ${unreadBefore.count}`,
)

// 标记最早的 3 条已读 → 10 条里 7 条未读
for (const item of notifList.records.slice(-3)) {
  await api(`/interaction/notifications/${item.id}/read`, {
    method: 'PUT',
    token: notifAccount.token,
  })
}
const unreadAfterSeed = await api('/interaction/notifications/unread-count', {
  token: notifAccount.token,
})

// 注入这个新账号的会话并进入通知页
const notifLogin = await loginApi(notifUser)
await evaluate(`sessionStorage.setItem('codemark.session', ${JSON.stringify(
  JSON.stringify({
    auth: {
      token: notifLogin.token,
      userId: String(notifLogin.userId),
      nickname: notifLogin.nickname ?? '',
      profile: null,
      bootstrapping: false,
      bootstrapped: false,
    },
  }),
)})`)
const NOTIF_URL = `${BASE}/notifications`
await send('Page.navigate', { url: NOTIF_URL })
await sleep(2800)

const notifSnapshot = async () =>
  JSON.parse(
    await evaluate(`JSON.stringify({
      url: location.pathname + location.search,
      title: ${textOf('.page-head__title')},
      lede: ${textOf('.page-head__lede')},
      items: document.querySelectorAll('.notif-item').length,
      unread: document.querySelectorAll('.notif-item.is-unread').length,
      firstText: ${textOf('.notif-text')},
      firstType: ${textOf('.notif-type')},
      chips: [...document.querySelectorAll('.notif-filters .chip')].map(e => e.textContent.trim()),
      countText: ${textOf('.notif-count')},
      moreText: ${textOf('.notif-more')},
      markAllDisabled: (document.querySelector('.page-head__actions button')||{}).disabled ?? null,
      badgeText: ${textOf('.rail__badge')},
      bellExists: !!document.querySelector('.rail__item[aria-label]'),
      bellLabel: (document.querySelector('.rail__item[aria-label]')||{}).getAttribute?.('aria-label') || '',
      errorPanels: document.querySelectorAll('.nt-panel--error').length,
      emptyPanels: document.querySelectorAll('.nt-panel--empty').length,
    })`),
  )

const nt0 = await notifSnapshot()
console.log(JSON.stringify(nt0))

const EXPECT_TOTAL = Math.min(notifList.total, 10)
const EXPECT_UNREAD = unreadAfterSeed.count

check('通知页可访问（已登录）', nt0.url === '/notifications', nt0.url)
check('标题与说明已渲染', nt0.title === '通知' && nt0.lede.length > 0, `${nt0.title} / ${nt0.lede}`)
check('通知列表已加载第一页（10 条）', nt0.items === EXPECT_TOTAL, `实际 ${nt0.items}`)
check('未读通知与接口一致（7 条）', nt0.unread === Math.min(EXPECT_UNREAD, EXPECT_TOTAL), `实际 ${nt0.unread}`)
check('通知文案已渲染', nt0.firstText.length > 0, nt0.firstText.slice(0, 30))
check('类型标记已渲染', nt0.firstType.length > 0, nt0.firstType)
check('有状态与类型两排筛选（共 8 个筛选片）', nt0.chips.length === 8, nt0.chips.join('/'))
check('总数与接口一致', nt0.countText.includes(String(EXPECT_TOTAL)), nt0.countText)
check(
  '列表正常渲染（既没有错误面板也没有空态）',
  nt0.errorPanels === 0 && nt0.emptyPanels === 0,
  `错误 ${nt0.errorPanels} / 空态 ${nt0.emptyPanels}`,
)

/* ---------- 左侧导航铃铛与红点 ---------- */
console.log('\n--- 铃铛与红点 ---')
check('导航出现通知入口', nt0.bellExists === true)
check('红点显示未读数', nt0.badgeText.trim() === String(EXPECT_UNREAD), `实际 "${nt0.badgeText.trim()}"`)
check(
  '铃铛带无障碍说明（红点对读屏软件是隐形的）',
  nt0.bellLabel.includes(String(EXPECT_UNREAD)) && nt0.bellLabel.includes('未读'),
  nt0.bellLabel,
)

/* ---------- 筛选 ---------- */
console.log('\n--- 通知筛选 ---')
await clickByText('.notif-filters__row:first-child .chip', '已读')
const ntRead = await notifSnapshot()
const readCount = notifList.total - EXPECT_UNREAD
check('按"已读"筛选后只剩已读的那些', ntRead.items === readCount, `实际 ${ntRead.items} / 期望 ${readCount}`)
check('筛选结果里没有未读项', ntRead.unread === 0, `实际 ${ntRead.unread}`)
check('筛选状态写进地址栏（刷新/分享不丢）', ntRead.url.includes('isRead=1'), ntRead.url)

await clickByText('.notif-filters__row:nth-child(2) .chip', '审核')
const ntSystem = await notifSnapshot()
check(
  '再叠加类型筛选后只剩审核通知',
  ntSystem.items > 0 && ntSystem.items === readCount,
  `实际 ${ntSystem.items} / 期望 ${readCount}`,
)
check('地址栏同时带上 type=4', ntSystem.url.includes('type=4'), ntSystem.url)

await clickByText('.notif-filters__row:first-child .chip', '全部')
await clickByText('.notif-filters__row:nth-child(2) .chip', '全部')
const ntAll = await notifSnapshot()
check('清空筛选后恢复第一页', ntAll.items === EXPECT_TOTAL, `实际 ${ntAll.items}`)
check('清空筛选后地址栏不再带参数', !ntAll.url.includes('isRead'), ntAll.url)

/* ---------- 点击通知 → 跳转并标记已读 ---------- */
console.log('\n--- 点击通知 ---')
const clicked = await evaluate(`(() => {
  const items = [...document.querySelectorAll('.notif-item.is-unread')]
  const target = items.find(el => el.querySelector('.notif-jump'))
  if (!target) return 'NO_TARGET'
  const text = target.querySelector('.notif-text').textContent
  target.querySelector('.notif-btn').click()
  return text.slice(0, 24)
})()`)
await sleep(2200)

const afterOpen = await evaluate(`({
  path: location.pathname,
  unreadBadge: ${textOf('.rail__badge')},
  bellLabel: (document.querySelector('.rail__item[aria-label]')||{}).getAttribute?.('aria-label') || '',
})`)
console.log('点击的通知:', clicked, '→', JSON.stringify(afterOpen))

check(
  '点通知跳到对应的内容详情页',
  /^\/content\/\d{16,}$/.test(String(afterOpen.path)),
  String(afterOpen.path),
)
check(
  '跳转后红点立刻 -1（乐观更新 + 服务端校准都对）',
  String(afterOpen.unreadBadge).trim() === String(EXPECT_UNREAD - 1),
  `实际 "${String(afterOpen.unreadBadge).trim()}"`,
)
check(
  '导航无障碍说明同步更新',
  String(afterOpen.bellLabel).includes(`${EXPECT_UNREAD - 1} 条未读`),
  String(afterOpen.bellLabel),
)

// 点铃铛回通知页：SPA 跳转，不重载
await evaluate(`document.querySelector('.rail__item[aria-label]').click()`)
await sleep(2200)
const ntAfterRead = await notifSnapshot()
check('点铃铛能回到通知页', ntAfterRead.url === '/notifications', ntAfterRead.url)
check(
  '刚才点开的那条已不再计入未读',
  ntAfterRead.unread === EXPECT_UNREAD - 1,
  `实际 ${ntAfterRead.unread}`,
)
check('列表条数不变（标记已读不等于删除）', ntAfterRead.items === EXPECT_TOTAL, `实际 ${ntAfterRead.items}`)

/* ---------- 全部已读 ---------- */
console.log('\n--- 全部已读 ---')
await evaluate(`(() => {
  const btn = [...document.querySelectorAll('.page-head__actions button')].find(b => b.textContent.includes('全部已读'))
  if (btn) btn.click()
  return true
})()`)
await sleep(1800)

const ntAllRead = await notifSnapshot()
check('全部已读后没有未读项', ntAllRead.unread === 0, `实际 ${ntAllRead.unread}`)
check('列表仍是完整一页（标记已读不等于删除）', ntAllRead.items === EXPECT_TOTAL, `实际 ${ntAllRead.items}`)
check('全部已读后红点消失', ntAllRead.badgeText.trim() === '', `实际 "${ntAllRead.badgeText.trim()}"`)
check('全部已读后按钮被禁用（没有未读可清）', ntAllRead.markAllDisabled === true)

await clickByText('.notif-filters__row:first-child .chip', '未读')
const ntEmpty = await notifSnapshot()
check(
  '切到"未读"筛选后显示的是空态面板，不是错误面板',
  ntEmpty.items === 0 && ntEmpty.emptyPanels === 1 && ntEmpty.errorPanels === 0,
  `${ntEmpty.items} 条 / 空态 ${ntEmpty.emptyPanels} / 错误 ${ntEmpty.errorPanels}`,
)

/* ---------- 未登录访问通知页 ---------- */
console.log('\n--- 未登录访问通知页 ---')
await logout()
await send('Page.navigate', { url: NOTIF_URL })
await sleep(2400)
const notifGuardUrl = await evaluate(`location.pathname + location.search`)
check(
  '未登录访问 /notifications 跳转登录并带回跳地址',
  String(notifGuardUrl).startsWith('/login') && String(notifGuardUrl).includes('redirect'),
  String(notifGuardUrl),
)

/* ---------- 未登录时导航没有红点 ---------- */
await send('Page.navigate', { url: `${BASE}/` })
await sleep(2600)
const badgeWhenLoggedOut = await evaluate(`(document.querySelector('.rail__badge')||{}).textContent ?? ''`)
check('未登录时导航没有红点（没有通知可看）', String(badgeWhenLoggedOut).trim() === '')
check(
  '未登录时首页正常渲染（清理会话没有把页面弄崩）',
  (await evaluate(`document.querySelectorAll('article').length`)) === 10,
)

// 清理通知夹具：逻辑删除内容即可，临时账号和通知不参与其他用例
for (const id of fixtureIds) {
  await deleteContent(notifAccount.token, id)
}

/* ==================================================================
   管理后台
   ================================================================== */

console.log('\n--- 管理后台 ---')

/* ---------- 非管理员访问后台应被挡回首页 ---------- */
await login('1910000000000000001') // 阿林：普通用户
await send('Page.navigate', { url: `${BASE}/admin` })
await sleep(2600)
const adminGuardPath = await evaluate(`location.pathname`)
check('非管理员访问 /admin 被守卫挡回首页（不是看到 403 空页面）', adminGuardPath === '/', String(adminGuardPath))
check(
  '非管理员看不到后台入口',
  (await evaluate(`!document.body.textContent.includes('管理后台')`)) === true,
)

/* ---------- 管理员进入后台 ---------- */
await login('1910000000000000010')
await send('Page.navigate', { url: `${BASE}/admin` })
await sleep(2800)

const adminCounts = {
  pending: (await api('/admin/contents?status=0&size=1', { token: adminAccount.token })).total,
  published: (await api('/admin/contents?status=1&size=1', { token: adminAccount.token })).total,
  down: (await api('/admin/contents?status=2&size=1', { token: adminAccount.token })).total,
  all: (await api('/admin/contents?status=all&size=1', { token: adminAccount.token })).total,
}

const adminSnapshot = async () =>
  JSON.parse(
    await evaluate(`JSON.stringify({
      url: location.pathname,
      title: ${textOf('.page-head__title')},
      modes: [...document.querySelectorAll('.admin-mode')].map(e => String(e.textContent ?? '').replace(/\\s+/g, '').trim()),
      activeMode: ${textOf('.admin-mode.is-on')},
      rows: document.querySelectorAll('.admin-table tbody tr').length,
      firstTitle: ${textOf('.admin-link')},
      firstHref: (document.querySelector('.admin-link')||{}).getAttribute?.('href') || '',
      firstAuthor: ${textOf('.admin-author')},
      firstStatus: ${textOf('.admin-table .admin-st')},
      actions: [...document.querySelectorAll('.admin-table tbody tr:first-child .admin-actions .btn')].map(b => String(b.textContent ?? '').trim()),
      pendingPanels: document.querySelectorAll('.admin .pending').length,
      hasSearch: !!document.querySelector('.admin-search input'),
      modeCounts: {
        review: ${textOf('.admin-mode.is-on .admin-mode__cnt')},
      },
    })`),
  )

const adm0 = await adminSnapshot()
console.log(JSON.stringify(adm0))
console.log('接口基线:', JSON.stringify(adminCounts))

check('管理员可访问 /admin', adm0.url === '/admin', adm0.url)
check('页面标题渲染', adm0.title === '管理后台', adm0.title)
check(
  '包含内容审核、用户管理与标签管理三个模式',
  ['内容审核', '用户管理', '标签管理'].every((m) => adm0.modes.some((x) => x.startsWith(m))),
  adm0.modes.join('/'),
)
check('默认停在内容审核', adm0.activeMode.startsWith('内容审核'), adm0.activeMode)
check(
  '审核队列默认只列待审核（与接口一致）',
  adm0.rows === Math.min(adminCounts.pending, 50),
  `页面 ${adm0.rows} / 接口 ${adminCounts.pending}`,
)
check('列表里是待审核状态', adm0.firstStatus === '待审核', adm0.firstStatus)
check('行首条有标题与作者', adm0.firstTitle.length > 0 && adm0.firstAuthor.length > 0)
check('每行有「通过 / 驳回」两个操作', adm0.actions.join('/') === '通过/驳回', adm0.actions.join('/'))
check('有搜索框', adm0.hasSearch === true)
check('没有错误面板', adm0.pendingPanels === 0)

/* ---------- 审核：通过自己刚发布的那条 ---------- */
console.log('\n--- 审核：通过一条 ---')
const approveTarget = adm0.firstTitle
check('待审核队列首条就是要通过的那条', approveTarget === publishTitle, `${approveTarget} / 期望 ${publishTitle}`)

await evaluate(`(() => {
  const btn = [...document.querySelectorAll('.admin-table tbody tr:first-child .admin-actions .btn')]
    .find(b => b.textContent.trim() === '通过')
  btn.click()
  return true
})()`)
await sleep(2200)

const admApproved = await adminSnapshot()
check(
  '通过后该条从待审核队列消失',
  admApproved.rows === Math.min(adminCounts.pending - 1, 50),
  `实际 ${admApproved.rows} / 期望 ${Math.min(adminCounts.pending - 1, 50)}`,
)
check('队列里换成了另一条', admApproved.firstTitle !== approveTarget, `${approveTarget} → ${admApproved.firstTitle}`)

await clickByText('.chip', '已发布')
const publishedRows = await evaluate(
  `[...document.querySelectorAll('.admin-table .admin-link')].map(a => a.textContent.trim())`,
)
check(
  '切到「已发布」能看到刚通过的那条',
  publishedRows.includes(approveTarget),
  publishedRows.slice(0, 3).join(' / '),
)

/* ---------- 审核：驳回（理由必填） ---------- */
console.log('\n--- 审核：驳回一条 ---')
const rejectTitle = `E2E 驳回目标 ${stamp}`
const rejectId = await publishPending(probe.token, rejectTitle)

/*
 * 从「已发布」切回「待审核」会重新拉列表；新发布的内容按创建时间倒序排第一。
 *
 * ⚠️ 这里刻意不用后台的标题搜索：真后端的 4.1 keyword 参数当前会返回 500
 * （`GET /api/admin/contents?status=0&keyword=...`），前端没问题，是后端
 * 查询条件没接住。用「最新一条」定位既绕开了这个缺陷，也更贴近管理员的
 * 真实操作顺序（刚提交的投稿就在队首）。
 */
await clickByText('.chip', '待审核')
await sleep(1600)

const rejectRow = await evaluate(`JSON.stringify({
  rows: document.querySelectorAll('.admin-table tbody tr').length,
  title: ${textOf('.admin-link')},
  status: ${textOf('.admin-table .admin-st')},
})`)
const rr = JSON.parse(rejectRow)
check('待审核队列首条就是刚发布的驳回目标', rr.rows >= 1 && rr.title === rejectTitle, JSON.stringify(rr))
check('驳回前它是待审核状态', rr.status === '待审核', rr.status)

await evaluate(`(() => {
  const btn = [...document.querySelectorAll('.admin-table tbody tr:first-child .admin-actions .btn')]
    .find(b => b.textContent.trim() === '驳回')
  btn.click()
  return true
})()`)
await sleep(900)

const dlg = JSON.parse(
  await evaluate(`JSON.stringify({
    visible: !!document.querySelector('.dlg--reason'),
    title: ${textOf('.dlg--reason .dlg__title')},
    hasInput: !!document.querySelector('#reject-reason'),
    confirmText: ${textOf('.dlg--reason .dlg__btn.is-primary')},
  })`),
)
console.log('驳回弹框:', JSON.stringify(dlg))
check('点驳回弹出理由输入框', dlg.visible === true && dlg.hasInput === true)
check('弹框标题与主按钮文案正确', dlg.title.includes('驳回') && dlg.confirmText === '驳回', `${dlg.title}/${dlg.confirmText}`)

// 空理由不能提交
await evaluate(`document.querySelector('.dlg--reason .dlg__btn.is-primary').click()`)
await sleep(600)
const empty = JSON.parse(
  await evaluate(`JSON.stringify({
    stillOpen: !!document.querySelector('.dlg--reason'),
    errorText: ${textOf('.dlg--reason .field__err')},
  })`),
)
check(
  '空理由被前端拦住（弹框不关，给出提示）',
  empty.stillOpen === true && empty.errorText.length > 0,
  empty.errorText,
)

const REJECT_REASON = 'E2E 驳回理由：标题与内容不符，且含推广链接'
await setValue('#reject-reason', REJECT_REASON, 'textarea')
await sleep(500)
await evaluate(`document.querySelector('.dlg--reason .dlg__btn.is-primary').click()`)
await sleep(2200)

const afterReject = await adminSnapshot()
check(
  '驳回后该条离开待审核队列',
  afterReject.rows === Math.min(adminCounts.pending - 1, 50) &&
    afterReject.firstTitle !== rejectTitle,
  `行 ${afterReject.rows} / 首条 ${afterReject.firstTitle}`,
)

await clickByText('.chip', '已下架')
const downList = JSON.parse(
  await evaluate(`JSON.stringify(
    [...document.querySelectorAll('.admin-table tbody tr')].map(r => ({
      title: String(r.querySelector('.admin-link')?.textContent ?? '').trim(),
      status: String(r.querySelector('.admin-st')?.textContent ?? '').trim(),
    }))
  )`),
)
const downHit = downList.find((row) => row.title === rejectTitle)
check('「已下架」里能看到刚驳回的那条', downHit !== undefined, `共 ${downList.length} 行`)
check('被驳回的内容状态标记为已下架', downHit?.status === '已下架', String(downHit?.status))

/* ---------- 驳回理由会发给作者 ---------- */
console.log('\n--- 驳回后作者收到通知 ---')
const authorNotifs = await api('/interaction/notifications?page=1&size=20', {
  token: probe.token,
})
const reviewNotif = authorNotifs.records.find((n) => n.type === 4 && n.relatedId === rejectId)
console.log('作者的审核通知:', JSON.stringify(reviewNotif ?? null))

check('作者收到了一条指向该内容的审核通知', reviewNotif !== undefined, reviewNotif ? 'found' : 'missing')
check('审核通知的类型是 4（后端 Day24 的 REVIEW）', reviewNotif?.type === 4, String(reviewNotif?.type))
check(
  '驳回理由写在通知里（作者知道为什么没过）',
  String(reviewNotif?.content ?? '').includes('推广链接'),
  String(reviewNotif?.content ?? '').slice(0, 60),
)
check(
  '审核通知带触发者（执行审核的管理员），不是空对象',
  reviewNotif?.sender !== null && reviewNotif?.sender?.nickname?.length > 0,
  JSON.stringify(reviewNotif?.sender),
)
check('通知是未读状态（新通知要能提醒到作者）', reviewNotif?.isRead === 0, String(reviewNotif?.isRead))

/* ---------- 用户管理 ---------- */
console.log('\n--- 用户管理 ---')
await clickMode('用户管理')

const usersSnapshot = async () =>
  JSON.parse(
    await evaluate(`JSON.stringify({
      activeMode: ${textOf('.admin-mode.is-on')},
      headers: [...document.querySelectorAll('.admin-table th')].map(e => String(e.textContent ?? '').trim()),
      rows: document.querySelectorAll('.admin-table tbody tr').length,
      nicknames: [...document.querySelectorAll('.admin-name')].map(e => String(e.textContent ?? '').trim()),
      usernames: [...document.querySelectorAll('.admin-table tbody tr')].map(r => String(r.children[1]?.textContent ?? '').trim()),
      roles: [...document.querySelectorAll('.admin-table .admin-st--role, .admin-table .admin-role-user')].map(e => String(e.textContent ?? '').trim()),
      counts: [...document.querySelectorAll('.admin-table tbody tr')].map(r => String(r.children[3]?.textContent ?? '').trim()),
      statuses: [...document.querySelectorAll('.admin-st--ok, .admin-st--down')].map(e => String(e.textContent ?? '').trim()),
      disabledButtons: [...document.querySelectorAll('.admin-actions .btn')].filter(b => b.disabled).map(b => String(b.textContent ?? '').trim()),
      myMarkers: document.querySelectorAll('.admin-me').length,
      hasPasswordColumn: document.body.textContent.includes('password'),
      keyword: (document.querySelector('.admin-search input')||{}).value ?? '',
    })`),
  )

const usr = await usersSnapshot()
console.log(JSON.stringify(usr))

check('切到用户管理模式', usr.activeMode.startsWith('用户管理'), usr.activeMode)
check(
  '表头是契约 4.3 的字段',
  usr.headers.includes('用户名') && usr.headers.includes('角色') && usr.headers.includes('内容数'),
  usr.headers.join('/'),
)
check('用户列表渲染了第一页', usr.rows >= 10, `实际 ${usr.rows}`)
check('用户名已渲染', usr.usernames.every((u) => u.length > 0), usr.usernames.slice(0, 3).join('/'))
check('角色列渲染出普通用户', usr.roles.includes('普通用户'), usr.roles.slice(0, 4).join('/'))
check('⚠️ 页面上不出现 password 字样（不得返回密码）', usr.hasPasswordColumn === false)
check(
  '内容数不是全 0（由内容数据推导，不是写死的）',
  usr.counts.some((c) => c !== '0'),
  usr.counts.slice(0, 5).join(','),
)

const userSearch = async (keyword) => {
  await setValue('.admin-search input', keyword)
  await sleep(300)
  await evaluate(`document.querySelector('.admin-search .btn').click()`)
  await sleep(1500)
  return usersSnapshot()
}

/* 自己那一行：用用户名搜（库里昵称是“后台管理员”，不是假数据里的“码刻小管家”） */
const self = await userSearch(adminAccount.username ?? 'seed_000010')
check('搜索到当前登录的管理员', self.rows === 1 && self.myMarkers === 1, `行 ${self.rows} / 我 ${self.myMarkers}`)
const selfButton = JSON.parse(
  await evaluate(`(() => {
    const row = [...document.querySelectorAll('.admin-table tbody tr')].find(r => r.querySelector('.admin-me'))
    if (!row) return JSON.stringify({ missing: true })
    const btn = row.querySelector('.admin-actions .btn')
    return JSON.stringify({ text: btn.textContent.trim(), disabled: btn.disabled, title: btn.getAttribute('title') || '' })
  })()`),
)
check('自己那一行的按钮被禁用', selfButton.disabled === true, JSON.stringify(selfButton))
check('并说明原因（不能禁用自己）', String(selfButton.title).includes('自己'), String(selfButton.title))

/* 其他管理员：真实库里是 admin_test（昵称“测试管理员”） */
const otherAdmin = await userSearch('admin_test')
check('搜索到另一个管理员', otherAdmin.rows === 1, `实际 ${otherAdmin.rows}`)
check('角色列渲染出管理员', otherAdmin.roles.includes('管理员'), otherAdmin.roles.join('/'))
const otherButton = JSON.parse(
  await evaluate(`(() => {
    const btn = document.querySelector('.admin-table tbody tr .admin-actions .btn')
    if (!btn) return JSON.stringify({ missing: true })
    return JSON.stringify({ disabled: btn.disabled, title: btn.getAttribute('title') || '' })
  })()`),
)
check('⚠️ 其他管理员的禁用按钮也被禁用（不能互相锁死）', otherButton.disabled === true, JSON.stringify(otherButton))
check('并说明原因（不能禁用其他管理员）', String(otherButton.title).includes('其他管理员'), String(otherButton.title))

/* ---------- 禁用 / 启用一个普通用户 ---------- */
console.log('\n--- 禁用与启用普通用户 ---')
const lin = await userSearch('阿林')
check('搜索到普通用户「阿林」', lin.rows === 1, `实际 ${lin.rows}`)
check('普通用户的禁用按钮可用', lin.disabledButtons.length === 0, `禁用按钮 ${lin.disabledButtons.length}`)

await evaluate(`document.querySelector('.admin-table tbody tr .admin-actions .btn').click()`)
await sleep(900)
const disableDlg = await evaluate(`JSON.stringify({
  visible: !!document.querySelector('.dlg'),
  confirm: [...document.querySelectorAll('.dlg__btn')].map(b => b.textContent.trim()).join('|'),
})`)
check('点禁用弹出确认框', JSON.parse(disableDlg).visible === true, disableDlg)
await evaluate(`(() => {
  const btn = [...document.querySelectorAll('.dlg__btn')].find(b => b.textContent.trim() === '禁用')
  if (btn) btn.click()
  return true
})()`)
await sleep(2200)

const afterDisable = await usersSnapshot()
check(
  '禁用后该用户状态变为「已禁用」',
  afterDisable.statuses.includes('已禁用'),
  afterDisable.statuses.join(','),
)

await clickByText('.chip', '已禁用')
const disabledOnly = await usersSnapshot()
check('按「已禁用」筛选后只剩被禁用的账号', disabledOnly.rows >= 1, `实际 ${disabledOnly.rows}`)
check('筛出来的就是刚禁用的那个人', disabledOnly.nicknames.some((n) => n.includes('阿林')), disabledOnly.nicknames.join('/'))

/* 再启用回来 */
await evaluate(`(() => {
  const btn = [...document.querySelectorAll('.admin-actions .btn')].find(b => b.textContent.trim() === '启用')
  if (btn) btn.click()
  return true
})()`)
await sleep(2000)
await clickByText('.chip', '全部')
const afterEnable = await usersSnapshot()
check(
  '启用后「阿林」恢复为正常',
  afterEnable.statuses.some((s) => s === '正常'),
  `行 ${afterEnable.rows} / 关键词 ${afterEnable.keyword} / 状态 ${afterEnable.statuses.join(',')}`,
)

/* ---------- 筛选条件在模式切换后保留 ---------- */
await userSearch('阿林')
await clickMode('内容审核')
await clickMode('用户管理')
const keptFilters = await usersSnapshot()
check(
  '切走再切回来，搜索条件仍然保留（不是每次都重置）',
  keptFilters.rows === 1 && keptFilters.keyword === '阿林',
  `行 ${keptFilters.rows} / 关键词 ${keptFilters.keyword}`,
)

/* ---------- 标签管理 ---------- */
console.log('\n--- 标签管理 ---')
await clickMode('标签管理')
await sleep(1200)

const tagName = `E2E标签${stamp}`
await setValue('.admin-tag-create .admin-w-name', tagName)
await setValue('.admin-tag-create .admin-w-sort', '99')
await sleep(300)
await evaluate(`document.querySelector('.admin-tag-create .btn').click()`)
await sleep(1500)

const tagRows = await evaluate(`[...document.querySelectorAll('.admin-table tbody tr')].length`)
check('标签列表已渲染', Number(tagRows) > 0, `实际 ${tagRows}`)
check(
  '新标签出现在列表里',
  (await evaluate(`[...document.querySelectorAll('.admin-tag__name')].some(e => e.textContent.trim() === ${JSON.stringify(tagName)})`)) === true,
  tagName,
)

// 行内编辑
await evaluate(`(() => {
  const rows = [...document.querySelectorAll('.admin-table tbody tr')]
  const row = rows.find(r => r.querySelector('.admin-tag__name')?.textContent.trim() === ${JSON.stringify(tagName)})
  const btn = [...row.querySelectorAll('.admin-actions .btn')].find(b => b.textContent.trim() === '编辑')
  btn.click()
  return true
})()`)
await sleep(700)
check(
  '点编辑后该行变成输入框',
  (await evaluate(`!!document.querySelector('.admin-table .admin-w-edit')`)) === true,
)
await setValue('.admin-table .admin-w-edit', `${tagName}改`)
await sleep(300)
await evaluate(`(() => {
  const row = [...document.querySelectorAll('.admin-table tbody tr')].find(r => r.querySelector('.admin-w-edit'))
  const btn = [...row.querySelectorAll('.admin-actions .btn')].find(b => b.textContent.trim() === '保存')
  btn.click()
  return true
})()`)
await sleep(1600)
check(
  '保存后标签名更新',
  (await evaluate(`[...document.querySelectorAll('.admin-tag__name')].some(e => e.textContent.trim() === ${JSON.stringify(
    `${tagName}改`,
  )})`)) === true,
  `${tagName}改`,
)

// 删除
await evaluate(`(() => {
  const rows = [...document.querySelectorAll('.admin-table tbody tr')]
  const row = rows.find(r => r.querySelector('.admin-tag__name')?.textContent.trim() === ${JSON.stringify(`${tagName}改`)})
  const btn = [...row.querySelectorAll('.admin-actions .btn')].find(b => b.textContent.trim() === '删除')
  btn.click()
  return true
})()`)
await sleep(800)
await evaluate(`(() => {
  const btn = [...document.querySelectorAll('.dlg__btn')].find(b => b.textContent.trim() === '删除')
  if (btn) btn.click()
  return true
})()`)
await sleep(1600)
check(
  '删除后标签从列表消失',
  (await evaluate(
    `[...document.querySelectorAll('.admin-tag__name')].every(e => !e.textContent.includes(${JSON.stringify(tagName)}))`,
  )) === true,
)

/* ---------- 未登录访问后台 ---------- */
console.log('\n--- 未登录访问后台 ---')
await logout()
await send('Page.navigate', { url: `${BASE}/admin` })
await sleep(2400)
const adminAnonPath = await evaluate(`location.pathname + location.search`)
check(
  '未登录访问 /admin 跳登录并带回跳地址',
  String(adminAnonPath).startsWith('/login') && String(adminAnonPath).includes('redirect'),
  String(adminAnonPath),
)

// 清理审核夹具：内容逻辑删除（通过 / 驳回那两条）
for (const id of [publishedId, rejectId]) {
  await deleteContent(probe.token, id)
}

/* ==================================================================
   搜索（契约 2.10）
   ================================================================== */

console.log('\n--- 搜索 ---')
await logout()
await send('Page.navigate', { url: `${BASE}/search` })
await sleep(2600)

const searchSnapshot = async () =>
  JSON.parse(
    await evaluate(`JSON.stringify({
      url: location.pathname + location.search,
      hasInput: !!document.querySelector('.search-hero .searchbar input'),
      inputDisabled: (document.querySelector('.search-hero .searchbar input')||{}).disabled ?? null,
      inputValue: (document.querySelector('.search-hero .searchbar input')||{}).value ?? '',
      submitDisabled: (document.querySelector('.search-hero__row .btn')||{}).disabled ?? null,
      panelTitle: ${textOf('.search__panel .pending__title')},
      countText: ${textOf('.result-bar')},
      keywordShown: ${textOf('.result-bar__kw')},
      articles: document.querySelectorAll('article').length,
      ids: [...document.querySelectorAll('.cc__link')].map(a => a.getAttribute('href')),
      moreText: ${textOf('.search__more')},
      gridColumns: (() => {
        const el = document.querySelector('.search-grid')
        if (!el) return 0
        return getComputedStyle(el).gridTemplateColumns.split(' ').filter(Boolean).length
      })(),
    })`),
  )

const s0 = await searchSnapshot()
console.log(JSON.stringify(s0))

check('搜索页可访问', s0.url === '/search', s0.url)
check('有搜索输入框', s0.hasInput === true)
check('未登录也能用搜索框（公开接口）', s0.inputDisabled === null || s0.inputDisabled === false, `disabled=${s0.inputDisabled}`)
check('输入为空时提交按钮禁用', s0.submitDisabled === true, `disabled=${s0.submitDisabled}`)
check('还没搜过时显示引导而不是"没有结果"', s0.panelTitle.includes('搜点什么'), s0.panelTitle)

/* ---------- 从首页 Hero 搜索进入结果页 ---------- */
await send('Page.navigate', { url: `${BASE}/` })
await sleep(2600)
await setValue('.hero .searchbar input', 'Redis')
await sleep(400)
await evaluate(`(() => {
  const form = document.querySelector('.hero .searchbar')
  form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }))
  return true
})()`)
await sleep(2600)

const s1 = await searchSnapshot()
check('从首页搜索框跳到 /search 并带上关键词', s1.url.includes('keyword=Redis'), s1.url)
check('结果页回显关键词', s1.keywordShown === 'Redis', s1.keywordShown)
check('有结果条数统计', /条结果/.test(s1.countText), s1.countText)
check('渲染出结果卡片', s1.articles > 0, `实际 ${s1.articles} 条`)
check('搜索结果与首页同样是 3 列（宽屏）', s1.gridColumns === 3, `实际 ${s1.gridColumns} 列`)

/* ---------- 直接改地址栏搜索（可分享） ---------- */
await send('Page.navigate', { url: `${BASE}/search?keyword=Docker` })
await sleep(2600)
const s2 = await searchSnapshot()
check(
  '直接访问带关键词的 URL 也能搜（搜索状态可分享）',
  s2.keywordShown === 'Docker' && s2.articles > 0,
  `${s2.keywordShown} / ${s2.articles} 条`,
)
check('输入框同步为 URL 里的关键词', s2.inputValue === 'Docker', s2.inputValue)

/* ---------- 正文关键词也能搜到 ---------- */
await send('Page.navigate', {
  url: `${BASE}/search?keyword=${encodeURIComponent('再把变量一个个剥离出来')}`,
})
await sleep(2600)
const s3 = await searchSnapshot()
check('能搜到只在正文里出现的短语', s3.articles > 0, `${s3.articles} 条`)
check(
  '这些结果的标题里不含该短语（证明匹配的是正文）',
  (await evaluate(
    `[...document.querySelectorAll('.cc__link')].every(a => !a.textContent.includes('再把变量一个个剥离出来'))`,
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

/* ==================================================================
   个人主页（契约 1.6 / 1.9）
   ================================================================== */

console.log('\n--- 个人主页 ---')
const AUTHOR_LIN = '1910000000000000001'
const AUTHOR_ZHENG = '1910000000000000006'
const pendingTitle = `E2E 个人主页待审核 ${stamp}`
await login('1910000000000000006')
const pendingId = await publishPending(
  (await loginApi('1910000000000000006')).token,
  pendingTitle,
)
await sleep(600)

const profileSnapshot = async () =>
  JSON.parse(
    await evaluate(`JSON.stringify({
      url: location.pathname,
      name: ${textOf('.pname')},
      meMark: ${textOf('.pbadge')},
      stats: [...document.querySelectorAll('.pstat')].map(e => e.textContent.trim()),
      tabs: [...document.querySelectorAll('.ptab')].map(e => String(e.textContent ?? '').replace(/\\d+/g, '').trim()),
      activeTab: ${textOf('.ptab.is-on')},
      articles: document.querySelectorAll('article').length,
      countText: ${textOf('.profile__count')},
      panelTitle: ${textOf('.pending__title')},
      avatarText: ${textOf('.pavatar')},
      firstTitle: ${textOf('.cc__link')},
    })`),
  )

/* ---------- 别人的主页（匿名访问） ---------- */
await logout()
await send('Page.navigate', { url: `${BASE}/user/${AUTHOR_LIN}` })
await sleep(2600)

const p0 = await profileSnapshot()
console.log(JSON.stringify(p0))

check('匿名也能看别人的主页（公开页面）', p0.url === `/user/${AUTHOR_LIN}`, p0.url)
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
await evaluate(`document.querySelector('.cc__author').click()`)
await sleep(2400)
const fromCard = await evaluate(`location.pathname`)
check('点内容卡片里的作者名能进他的主页', /^\/user\/\d{16,}$/.test(String(fromCard)), String(fromCard))

/* ---------- 不存在的用户 ---------- */
await send('Page.navigate', { url: `${BASE}/user/1999999999999999999` })
await sleep(2400)
const missingUser = await evaluate(textOf('.pending__title'))
check('不存在的用户显示友好空态（而不是崩溃）', missingUser.length > 0, missingUser)

/* ---------- 自己的主页：能看见审核中的内容 ---------- */
console.log('\n--- 自己的主页 ---')
await login('1910000000000000006')
await send('Page.navigate', { url: `${BASE}/user/${AUTHOR_ZHENG}` })
await sleep(2800)

const p1 = await profileSnapshot()
console.log(JSON.stringify(p1))

check('自己的主页带「我」标记', p1.meMark === '我', `"${p1.meMark}"`)
check(
  '自己主页有三个分页签（已发布 / 审核中 / 已下架）',
  p1.tabs.join('/') === '已发布/审核中/已下架',
  p1.tabs.join('/'),
)
check('默认停在「已发布」', p1.activeTab.startsWith('已发布'), p1.activeTab)

await clickByText('.ptab', '审核中')
const p2 = await profileSnapshot()
check('切到「审核中」有内容（作者能看见自己的待审核投稿）', p2.articles > 0, `实际 ${p2.articles} 条`)
check(
  '审核中的首条就是刚用接口发的待审核内容',
  p2.firstTitle.includes(pendingTitle),
  p2.firstTitle,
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
await login('1910000000000000001')
await send('Page.navigate', { url: `${BASE}/user/${AUTHOR_ZHENG}` })
await sleep(2800)

const p4 = await profileSnapshot()
check('换人后不再显示「我」标记', p4.meMark === '', `"${p4.meMark}"`)
check('别人的主页只有「已发布」一个标签', p4.tabs.join('/') === '已发布', p4.tabs.join('/'))

const linToken = (await loginApi('1910000000000000001')).token
const escalate = await api(`/user/contents?userId=${AUTHOR_ZHENG}&status=0&size=50`, {
  token: linToken,
})
console.log(
  '越权尝试返回:',
  JSON.stringify({ total: escalate.total, statuses: [...new Set(escalate.records.map((c) => c.status))] }),
)
check(
  '⚠️ 带别人的 userId + status=0 拿不到他的待审核内容',
  ![...new Set(escalate.records.map((c) => c.status))].includes(0),
  `返回的状态集合 ${JSON.stringify([...new Set(escalate.records.map((c) => c.status))])}`,
)
check(
  '越权尝试返回的仍是他已发布的那些（口径被强制为 status=1）',
  [...new Set(escalate.records.map((c) => c.status))].every((s) => s === 1),
  JSON.stringify([...new Set(escalate.records.map((c) => c.status))]),
)

const ownPending = await api('/user/contents?status=0&size=50', { token: linToken })
// 让对照组也有数据：先给阿林发一条待审核内容，再确认「不传 userId」能拿到它
const linPendingId = await publishPending(linToken, `E2E 阿林待审核 ${stamp}`)
const ownPendingAfter = await api('/user/contents?status=0&size=50', { token: linToken })
check(
  '（对照）不传 userId 时能拿到自己的待审核内容',
  ownPendingAfter.records.some((c) => c.id === linPendingId),
  `自己的待审核 ${ownPendingAfter.total} 条（原先 ${ownPending.total} 条）`,
)
await deleteContent(linToken, linPendingId)

// 清理个人主页夹具
await deleteContent((await loginApi('1910000000000000006')).token, pendingId)

/* ==================================================================
   404
   ================================================================== */

console.log('\n--- 404 ---')
await send('Page.navigate', { url: `${BASE}/no-such-page-${stamp}` })
await sleep(2000)
check(
  '未知路由显示 404 页面',
  (await evaluate(textOf('.nf__title'))).includes('不存在'),
  await evaluate(textOf('.nf__title')),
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
