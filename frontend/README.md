# 码刻 CodeMark — 前端（React）

> 记录技术成长，分享代码瞬间
> 面向在校学生与入门开发者的轻量化技术短内容成长社区

技术栈：**React 18 + Vite 6 + TypeScript 5.7 + Zustand 5 + react-router 6 + MSW 2.7 + video.js 8.24**

> 迁移说明：本目录是 React 版实现，已接管前端入口。
> 迁移前的 Vue 3 实现归档在 [`../frontend-vue/`](../frontend-vue/)，仅作参考，不再启动。

---

## 快速开始

### 环境要求

| 依赖 | 版本 | 说明 |
| --- | --- | --- |
| Node.js | ≥ 20.19 | 本机已验证 v24.16.0 |
| pnpm | ≥ 10 | 本机已验证 11.8.0 |

> **为什么用 pnpm**：本机不允许写入 npm 全局缓存目录（`EPERM`），
> pnpm 的 store 落在工作区内（`.pnpm-store/`），不受影响。

### 命令

```bash
pnpm install          # 安装依赖
pnpm dev              # 启动开发服务器 → http://localhost:5173
pnpm build            # 类型检查 + 生产构建
pnpm typecheck        # 仅类型检查
pnpm test             # 单元测试（421 项）
pnpm e2e              # 端到端（229 项，需先 pnpm dev + 后端已启动）
```

### 后端依赖

前端只发相对路径 `/api`，由 `vite.config.ts` 代理到**网关 `http://localhost:8080`**。

```bash
# 需要 JDK 17
cd ../codemark-parent
mvn -DskipTests package
# 再分别启动 gateway / user-service / content-service / interaction-service
```

- `.env.development` 里 `VITE_USE_MOCK=false`：默认全部直连真后端。
- 改成 `true` 时，MSW 只代理「后端尚未实现」的接口（见 `src/mocks/handlers.ts` 的状态表），
  已实现的接口仍然走真链路 —— **永远不要用 mock 掩盖已实现的接口**。

---

## 目录结构

```
frontend/
├── scripts/
│   └── e2e-check.mjs         CDP 端到端脚本（229 项，含真实备份/夹具）
├── public/
│   └── e2e-sample.mp4        e2e 用真实短视频（Range / seek / 弹幕链路）
├── src/
│   ├── api/                  接口层：所有 URL 只在这里出现
│   │   ├── types.ts              契约类型（与 docs/api.md 对应）
│   │   ├── error-codes.ts        错误码 → 用户文案
│   │   ├── http.ts               axios 封装：token 注入、拆信封、统一错误
│   │   ├── user.ts / content.ts / interaction.ts / admin.ts
│   ├── app/
│   │   ├── router.tsx            路由表 + 鉴权守卫 + 标题
│   │   ├── guards.tsx            RequireAuth / RequireAdmin / RedirectIfAuthed
│   │   ├── store/                Zustand：auth / notifications / toast
│   │   ├── persist.ts            与 Vue 版兼容的 sessionStorage 持久化
│   │   └── unauthorized.ts       401 并发去重
│   ├── components/           可复用组件（Button / Chip / ContentCard / CommentSection /
│   │                          DanmakuLayer / VideoPlayer / ConfirmDialog / Toaster …）
│   ├── hooks/                有状态逻辑（useDanmakuPlayback / useComments / useBufferOverlay …）
│   ├── pages/                页面（首页 / 搜索 / 详情 / 发布 / 通知 / 个人主页 / 后台 / 404）
│   ├── mocks/                MSW：只拦未实现接口 + 假数据 + 数据层测试
│   ├── styles/               设计令牌 tokens.css + base.css + 页面级 CSS
│   └── utils/                纯函数：弹幕调度、分片池、Markdown、时间、校验、昵称兜底
├── vite.config.ts            Range 请求支持 + 开发代理 + 手动分包
└── package.json
```

---

## 几个关键设计决策

### 1. 契约先行，URL 只出现在 `src/api/`

组件里不允许出现 `/api/...` 字符串。契约真源是 [`docs/api.md`](docs/api.md)：
全部接口、错误码、分页约定与 TS 类型映射都在这一个文件里。

### 2. 视觉系统用设计令牌，不引组件库

Element Plus 已随 Vue 版一起退役。全站视觉由 `src/styles/tokens.css`
（2px 墨线 + 硬投影 + 荧光笔黄）与组件自有 CSS 组成，避免「组件库默认样式 × 主题覆盖」
两层样式互相打架。

### 3. 弹幕不使用现成组件

时间调度在 `src/utils/danmaku.ts`（纯函数，可单测），
数据与 seek/replay 在 `src/hooks/useDanmakuPlayback.ts`，
DOM 渲染在 `src/components/DanmakuLayer.tsx`（手工增删节点，不走 React 列表）。

**两个时钟不能混**：出现时机由视频时钟（`currentTime`）决定，
滚动动画由墙钟（CSS animation）驱动。混用会导致「暂停时弹幕继续冒」或「倍速时弹幕变快」。

### 4. 视频播放器：外层归 React，内层归 video.js

`VideoPlayer` 固定三层 DOM：
`div.cm-player.stage__player → div[data-vjs-player] → video`。
把 `className` 直接挂在 `data-vjs-player` 上会被 video.js 改名吃掉，定位样式随之失效。

另：`vite.config.ts` 的 Range 中间件**必须显式设置 `Content-Type`**，
否则 Chrome 会报 `MEDIA_ERR_SRC_NOT_SUPPORTED`（CODE:4）。

### 5. token 存 sessionStorage，格式与 Vue 版兼容

持久化键仍是 `codemark.session`（`{ auth: {...} }`），
登录态恢复靠 `/api/user/me`，不靠 localStorage。

---

## 验证

```bash
pnpm typecheck   # 1. 类型
pnpm test        # 2. 单元 421 项
pnpm e2e         # 3. 端到端 229 项（真实浏览器 + 真后端）
pnpm build       # 4. 生产构建（含 videojs 独立分包）
```

`pnpm e2e` 覆盖首页分页/筛选、详情页点赞往返、视频 seek 后弹幕按时间渲染、
弹幕开关与频率限制、评论两级结构与删除、发布流程、通知筛选/已读、
管理后台审核/用户/标签、搜索、个人主页与越权防护、404。
脚本会自己注册临时用户并造通知夹具，跑完尽力清理（当前后端 DELETE 内容接口
返回 500，清理可能失败，不影响断言）。
