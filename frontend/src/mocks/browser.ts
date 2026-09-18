import { setupWorker } from 'msw/browser'

import { handlers } from './handlers'

/**
 * 浏览器端 MSW worker
 * 需要 public/mockServiceWorker.js（由 `pnpm exec msw init public --save` 生成）
 */
export const worker = setupWorker(...handlers)
