# 前端迁移到 React + Vite：改动面评估与迁移方案

> 目标：回答「把现有 Vue 3 前端重构为 React + Vite，改动面有多大」，并给出可执行的迁移路径。
> 结论基于对 [frontend/](file:///d:/Program/CodeMark/frontend) 全部 97 个源码文件的实测统计，非估算。

---

## 一、直接结论

**规模**：前端源码 97 个文件 / **20,695 行**（`src` 下 94 文件；另有 `scripts/e2e-check.mjs` 1,814 行）。
其中非测试源码 16,164 行、测试 4,531 行。

**改动面构成**：

| 类别 | 行数 | 占比 | 迁移动作 |
| --- | --- | --- | --- |
| 框架无关源码（`api/` `utils/` `mocks/` `styles/tokens+base`） | ~6,150 | 30% | **直接搬入**，零改写 |
| 框架无关测试（对应的 `*.spec.ts`） | ~3,710 | 18% | **直接搬入**，仅调整 test runner 配置 |
| Vue 组件与页面（22 个 `.vue`） | 8,063 | 39% | **全量重写**（其中 3,684 行是 `<style scoped>`，可改造复用） |
| Vue 状态 / 路由 / 入口 / 类型声明 | ~1,050 | 5% | 重写 |
| Composable 及其测试（`composables/`） | ~1,940 | 9% | 重写为 React hooks |
| **e2e 脚本**[e2e-check.mjs](file:///d:/Program/CodeMark/frontend/scripts/e2e-check.mjs) | 1,814 | 额外 | 大改 / 重写选择器 |

**一句话**：**约 48%（9.9k 行）可直接复用，约 52%（10.9k 行）需要重写**，另加 1.8k 行 e2e 需要返工。

**关键判断**：这不是"推倒重来"。项目里最难的业务复杂度——弹幕时间调度、评论层级归一、上传分片池、Markdown 解析、契约类型、MSW mock 数据——**全部落在框架无关层，可 1:1 搬走**。需要重写的部分 80% 是"模板语法 + 状态声明"的机械转换（`ref`/`computed` → `useState`/`useMemo`，`v-for`/`v-if` → `map`/条件渲染，`<el-*>` → 目标组件库），真正的"业务逻辑再思考"很少。

**风险不在代码量，在三个地方**：① 组件库替换（Element Plus → antd/MUI）导致 3.7k 行 scoped CSS 与主题覆盖层重做；② 220 项 e2e 断言依赖 DOM 结构与中文文案，需逐条复验；③ Vue 特有的响应式陷阱（如弹幕的"两个时钟"、`watch` 受控重建分配器）在 React 里换了一套等价机制，容易在移植时悄悄改坏。

---

## 二、现状盘点（实测）

当前栈：**Vue 3.5 + Vite 6 + TS 5.7 + Element Plus 2.9 + Pinia 2.3 + vue-router 4.5 + MSW 2.7 + video.js 8.24**（见 [package.json](file:///d:/Program/CodeMark/frontend/package.json)）。

按模块的耦合度分级：

| 模块 | 文件 | 行数 | Vue 耦合 | 说明 |
| --- | --- | --- | --- | --- |
| `api/` | 8 | 1,161 | **无** | axios 封装 + 契约类型 + 错误码，纯 TS。`http.ts` 用事件回调而非 store 依赖，天然解耦 |
| `utils/` | 23 | 2,883 | **几乎无** | 纯函数：弹幕调度、分片池、Markdown、时间、校验。仅 `validation.ts` 引 Element Plus 的 `FormItemRule` 类型 |
| `mocks/` | 22 | 5,465 | **无** | MSW handlers + 内存假数据 + 数据层测试。MSW 与框架无关，是 React 侧的最大红利 |
| `styles/` | 3 | 450 | 部分 | `tokens.css`/`base.css` 通用；`element-theme.css`（103 行）需换成新组件库主题层 |
| `composables/` | 11 | 1,937 | **高** | `ref`/`computed`/`watch`/`onMounted` 驱动 → 重写为 hooks |
| `stores/` | 3 | 375 | **高** | Pinia store + 自实现持久化插件 → Zustand/Redux + persist |
| `components/` | 11 | 2,906 | **高** | `.vue` SFC（模板 + `defineProps` + scoped CSS）→ 全量重写 |
| `views/` | 10 | 5,438 | **高** | 同上，最大单文件 [ContentDetailView.vue](file:///d:/Program/CodeMark/frontend/src/views/content/ContentDetailView.vue) 1,345 行 |
| `router/` + `main.ts` + `App.vue` | 3 | 234 | **高** | vue-router 守卫、应用装配、401 广播接线 |
| `types/*.d.ts` | 3 | 146 | **高** | `auto-imports.d.ts`/`components.d.ts` 是 Vue 插件生成物，迁移后废弃 |

### 外部耦合（几乎为零，这是好消息）

- [start-all.cmd](file:///d:/Program/CodeMark/start-all.cmd) / `frontend-start.cmd` 只做 `cd frontend && pnpm dev`，与框架无关。
- Nginx 只代理 `/media` 与静态 `dist`，与框架无关。
- `vite.config.ts` 的 `rangeRequestPlugin()`（视频 Range 支持）与 `server.watch.ignored`（EBUSY 防护）**是框架无关的 Vite 层代码，可原样保留**——只有 `plugins: [vue()]`、AutoImport、Components 三处需要换。
- 文档里提到 Vue 选型（[码刻CodeMark.md](file:///d:/Program/CodeMark/docs/码刻CodeMark.md)、[CodeMark架构总览.html](file:///d:/Program/CodeMark/docs/CodeMark架构总览.html)、[程序员思路.md](file:///d:/Program/CodeMark/docs/程序员思路.md)）需同步改写，属文档成本。

---

## 三、改动面分层明细

### Level A —— 零改写，直接编译进 React 工程（~6,150 行）
- `src/api/*.ts`（7 个源文件）：`http.ts`、`types.ts`、`error-codes.ts`、`user.ts`、`content.ts`、`interaction.ts`、`admin.ts`。全部保持原样，只有 `import.meta.env` 用法在 Vite 下完全一致。
- `src/utils/*.ts`（12 个源文件）：弹幕、分片、Markdown、时间、昵称、会话存储、上传限额、视频。唯一动作：`validation.ts` 里 `FormItemRule` 类型改为目标库的等价类型（或退化为自研规则类型）。
- `src/mocks/**`（17 个源文件 + 假数据）：MSW 与框架无关，`handlers.ts` 路由顺序等注释里的坑同样适用。
- `src/styles/tokens.css` + `base.css`：设计令牌是纯 CSS 变量，与新组件库共存。
- 配套测试 ~3,710 行：`mocks/*.spec.ts`、`utils/*.spec.ts`、`api/error-codes.spec.ts` —— **只有 2 个 spec 引 `vue`**（见下），其余可整包搬入后直接跑。

### Level B —— 轻微改造（&lt;300 行）
- `composables/useBufferOverlay.spec.ts`、`useDanmakuPlayback.spec.ts`：因为 `import { ref } from 'vue'` 才需改；业务断言不变。
- `api/types.ts` 无需改；`utils/validation.ts` 一处类型替换。
- `vite.config.ts`：删 `@vitejs/plugin-vue` + AutoImport/Components/ElementPlusResolver，加 `@vitejs/plugin-react`；**Range 插件与 watcher 防护保留**。

### Level C —— 全量重写（~10,900 行）
- **11 个组件**（2,906 行）：`AppHeader`/`ContentCard`/`CommentSection`/`CommentItem`/`DanmakuLayer`/`VideoPlayer`/`FilePicker`/`ProseText`/`PendingPanel`/`Icon`/`BrandMark`。其中 `DanmakuLayer.vue` 的渲染逻辑本就是 `document.createElement` 手工建 DOM（刻意绕开响应式 diff），**几乎可原样迁到 React**（只把 `defineExpose` 换成 `useImperativeHandle`/ref）。
- **10 个页面**（5,438 行）：登录/注册/首页/详情/发布/搜索/通知/个人主页/后台/404。详情页与后台页最大，是重写量重心。
- **11 个 composable → hooks**（1,116 行 + 821 行测试）：`useComments`、`useDanmakuPlayback`、`useChunkUpload`、`useFileUpload`、`useBufferOverlay`、`useNotificationCenter`、`useInteractionFeedback`。
- **3 个 store → 状态方案**（375 行）：`auth`、`notifications`、`persist`（自实现持久化插件）。推荐 Zustand + `persist` 中间件（语义与现有 `sessionStorage` 格式可保持一致，见风险 6）。
- **路由**（138 行）：vue-router → react-router，`beforeEach` 守卫（鉴权 / 管理员两道门 / 标题）改为 `<Route loader>` 或 `<RequireAuth>` 包装。
- **入口**（[main.ts](file:///d:/Program/CodeMark/frontend/src/main.ts) 77 行）：`createApp`/Pinia/ElementPlus 装配 + **401 并发去重跳登录**接线 → React `createRoot` + Provider + 等价的一次性订阅。
- **`types/*.d.ts`**（146 行）：Vue 插件生成物，废弃重来。
- **`styles/element-theme.css`**（103 行）：Element Plus 的 `--el-*` 覆盖层 → 换成目标组件库的主题变量。

### Level D —— e2e（1,814 行 / 220 项断言）
[e2e-check.mjs](file:///d:/Program/CodeMark/frontend/scripts/e2e-check.mjs) 用 CDP 驱动无头 Chrome，**不依赖 Vue**，但依赖 DOM 结构、class 名与中文文案。重写量取决于"是否保持等价 markup"：
- 若重写时保持相同 class 与文案 → 大量用例可复用，仅需修选择器；
- 若组件库替换导致 DOM 结构变化（antd 的表格/表单/弹窗 markup 与 Element Plus 差异大）→ 涉及表单校验、弹窗、后台表格的用例需逐条重写。

---

## 四、目标选型（建议 + 备选）

| 领域 | 现有 | 建议（等价移植，风险最低） | 备选 |
| --- | --- | --- | --- |
| 框架 | Vue 3.5 | React 18 + TS | React 19 |
| 构建 | Vite 6 | Vite 6（保留） | — |
| 路由 | vue-router | react-router 6（数据路由） | TanStack Router |
| 状态 | Pinia | Zustand（+ persist 中间件） | Redux Toolkit |
| 组件库 | Element Plus | **Ant Design 5**（中后台/表单生态最接近） | MUI、shadcn/ui + Radix |
| 请求 | axios（自封装） | **axios 保留**（`http.ts` 零改动） | TanStack Query 增补（可选） |
| Mock | MSW 2.7 | **MSW 保留**（零改动） | — |
| 播放器 | video.js 8.24 | **video.js 保留**（`VideoPlayer` 换壳） | — |
| 测试 | Vitest + vue-tsc | **Vitest 保留**；类型检查换 `tsc --noEmit` | — |

> `axios` / `MSW` / `video.js` / `Vitest` 四个关键依赖**在 React 下完全可用**，这是复用率能到 48% 的根本原因。

---

## 五、迁移方案（分阶段，可增量验证）

采用**同仓库原地迁移**（不新建仓库、不做微前端），每阶段结束都要求 `tsc --noEmit` + `vitest run` 通过。

### Phase 0 · 准备（不删旧代码）
1. 保留 `frontend/` 现状，在隔离分支操作。
2. 换 `vite.config.ts`：移除 vue/auto-import/components 插件，加 `@vitejs/plugin-react`；**保留 `rangeRequestPlugin`、`server.proxy`、`build.manualChunks`（`vue` 分块改为 `react`）、`watch.ignored`**。
3. `package.json`：删 Vue 全家桶与 Element Plus，加 React 全家桶；`build` 脚本的 `vue-tsc --noEmit` 改为 `tsc --noEmit`。

### Phase 1 · 契约层搬入（可直接跑绿）
- 整目录搬 `src/api/`、`src/utils/`、`src/mocks/`、`src/styles/tokens.css`+`base.css`，零改写。
- 跑 `vitest run`：预期 api/**、utils/**、mocks/** 的全部 spec 直接通过（这是"资产无损"的第一道验收）。
- 验收点：`error-codes.spec.ts`、`danmaku.spec.ts`、`comment-handlers.spec.ts`、`admin-handlers.spec.ts` 等全绿。

### Phase 2 · 基础设施
- 新建 `src/app/`：`router.tsx`（含鉴权守卫 + 标题）、`store/`（Zustand：`auth` + `notifications` + persist）、`query`（可选 TanStack Query）。
- 重写入口：`main.tsx`（`createRoot` + Provider + MSW 启动时序 + 401 并发去重订阅）。
- 保留 `persist` 的存储格式（`{ [storeId]: state }` 存于 sessionStorage），确保演示数据与既有调试脚本兼容。

### Phase 3 · 组件层（替换 Element Plus）
- 11 个组件逐个重写，**保持 class 名与文案不变**（这是保住 e2e 复用率的关键约束）。
- `DanmakuLayer`：`document.createElement` 逻辑原样搬，`defineExpose` → `useImperativeHandle`。
- `VideoPlayer`：video.js 集成逻辑搬入 `useEffect`，注意清理时机（对应 `onBeforeUnmount`）。
- scoped CSS → CSS Modules 或同名单文件 CSS，`tokens.css` 变量直接复用。

### Phase 4 · 页面迁移（按风险从低到高）
顺序：404 → 登录/注册 → 首页 → 搜索 → 个人主页 → 发布 → 通知 → 详情 → 后台。
- 每迁完一页，跑该页对应的 e2e 子集（见 Phase 5 的分组）。
- 详情页（1,345 行）与后台页（1,043 行）放最后，它们是重写量的 40%。

### Phase 5 · e2e 返工
- 先跑一遍旧脚本，把 FAIL 按"选择器失配 / 行为变化"分类。
- 选择器失配：改选择器（优先给关键元素加稳定的 `data-testid`）。
- 行为变化：逐条对照原断言语义（如"驳回必须填理由""`?userId=别人&status=0` 拿不到待审核"）。
- **保留原脚本里两个环境坑的规避**：Range 中间件、e2e profile 放系统临时目录。

### Phase 6 · 收尾
- 删除 `src/types/auto-imports.d.ts`、`components.d.ts`、`element-theme.css`。
- 更新 [frontend/README.md](file:///d:/Program/CodeMark/frontend/README.md)（技术栈、目录结构、验证命令）。
- 更新 `docs/` 三处 Vue 选型描述。
- 归组提交（遵循仓库既有 `type: 中文标题` 风格，提交前需用户确认）。

---

## 六、风险与已记录的坑（迁移时必须带走的知识）

现有代码注释里沉淀了 8 条踩坑记录，**迁移最危险的不是不会写 React，而是把这些知识搬丢**：

1. **弹幕两个时钟**（[DanmakuLayer.vue](file:///d:/Program/CodeMark/frontend/src/components/DanmakuLayer.vue) / [useDanmakuPlayback.ts](file:///d:/Program/CodeMark/frontend/src/composables/useDanmakuPlayback.ts)）：出现时机由视频时钟决定、滚动动画由墙钟驱动，混用会导致暂停时弹幕继续冒 / 倍速时弹幕变快。
2. **雪花 ID 必须是 string**（`api/types.ts`）：19 位数字超出 `Number.MAX_SAFE_INTEGER`，类型声明若放松会静默截断，症状是"列表能显示、点进详情查不到"。
3. **弹幕轨道分配器受控重建**：速度/轨道数变化必须 `new TrackAllocator()`，React 里对应"不要用 `useRef` 缓存初值"，需求上等价于"依赖变化必须重建"。
4. **MSW 只拦未实现接口，且路由声明顺序有语义**（`mocks/handlers.ts`）：`/search` 必须排 `/contents/:contentId` 之前。
5. **MSW 数据刷新即重置**：e2e 涉及"状态改变后仍应保持"的断言必须用 SPA 内部跳转而非整页重载。
6. **token 存 sessionStorage 且格式与 `pinia-plugin-persistedstate` 兼容**（[persist.ts](file:///d:/Program/CodeMark/frontend/src/stores/persist.ts)）：换 Zustand 时若格式不兼容，演示环境既有 session 会失效。
7. **401 并发去重**（[main.ts](file:///d:/Program/CodeMark/frontend/src/main.ts)）：一个页面并行 3–5 个请求同时 401，必须收敛成一次"清理 + 跳转"，不能依赖路由库对重复导航的忽略。
8. **Vite dev 不做 Range 请求**（`vite.config.ts`）：开发期视频进度条拖不动，生产（Nginx）没问题——**这段是框架无关的，务必保留**。

另有两个迁移特有的新增风险：
9. **`DanmakuLayer` 手工建 DOM + 全局 keyframes**：`prefers-reduced-motion` 降级与 `:deep()` 样式作用域在 CSS Modules 下写法不同，需重做。
10. **Element Plus 整包引入 939 kB**（README「已知限制」）：换库是顺带优化体积的机会，但要重做按需引入与主题链，属额外工作量。

---

## 七、待确认决策（影响方案与工期，需用户拍板）

1. **目标形态**：① 等价移植（保功能/保 markup，e2e 复用率最高，推荐）；② 借机重构（同时改信息架构、引 TanStack Query、重设计视觉）。②的改动面会显著大于本文估算。
2. **组件库**：Ant Design（最贴近 Element Plus 生态，推荐）/ MUI / shadcn+Radix（自由度高但组件要自己补，后台表格与表单成本上升）。
3. **是否保留原 `<style scoped>` CSS**：保留（改造选择器，工作量小）vs 借机换 CSS Modules/Tailwind（视觉统一但要重写 3.7k 行）。
4. **e2e 策略**：修复旧脚本（省钱）vs 借机换成 Playwright（更稳但要重写 1,814 行）。
5. **本次产出**：仅评估（本文）／评估 + 真正实施迁移。

---

## 八、验证方式（迁移后如何判定"没搬丢东西"）

三层，与现状一致但工具换壳：

```bash
pnpm tsc --noEmit   # 1. 类型：契约与代码是否一致（替代 vue-tsc）
pnpm test           # 2. 单元：Phase 1 搬入的 21 个框架无关 spec 应全绿（约 4.5k 行）
pnpm e2e            # 3. 端到端：真实浏览器渲染与交互（需先 pnpm dev）
```

**核心验收信号**（按顺序）：
1. Phase 1 结束时，`mocks/`、`utils/`、`api/` 的全部 spec 在 React 工程里直接通过 → 证明"业务资产无损"。
2. Phase 3 结束时，`Icon`/`ProseText`/`CommentSection` 等纯展示组件的 e2e 子集通过 → 证明组件语义等价。
3. Phase 5 结束时，220 项 e2e 中"业务规则类"断言全绿：审核驳回必填理由、`?userId=别人&status=0` 越权防护、弹幕 seek 后按时间渲染、通知去重、用户列表不含 password。
4. 全量结束后，`pnpm build` 产物体积不劣于现状（Element 939 kB chunk 应被替换/优化）。

**明确不做**：不在迁移中改后端契约、不改 `docs/api.md`、不做视觉重设计（除非决策 1 选②）。
