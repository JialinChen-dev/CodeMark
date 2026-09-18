/**
 * 标签元数据（开发期假数据）
 * ------------------------------------------------------------
 * ⚠️ 本目录（src/mocks/data/）下的所有数据都是**开发期假数据**，
 * 仅由 MSW 提供给「后端尚未实现」的接口。
 *
 * 集中放在一处的意义：后端接口就绪后，删掉整个 data/ 目录并把
 * handlers.ts 里对应几行去掉即可，应用代码零改动。
 *
 * 关于 contentCount：
 *   它**不在这里写死**。真实的标签计数必须等于实际引用条数，
 *   手工维护两份数据一定会漂移（我先手数错了 4 次）。
 *   所以这里只声明标签本身，contentCount 由 content.ts 从
 *   内容数据统计后组装（见 content.ts 末尾的 buildTags）。
 */

import type { TagBrief } from '@/api/types'

/** 标签元数据，不含 contentCount（由内容数据推导） */
export type TagMeta = TagBrief

export const TAG_META: TagMeta[] = [
  { id: '1900000000000000001', tagName: 'Redis', sort: 1 },
  { id: '1900000000000000002', tagName: 'Spring', sort: 2 },
  { id: '1900000000000000003', tagName: 'MySQL', sort: 3 },
  { id: '1900000000000000004', tagName: 'Java', sort: 4 },
  { id: '1900000000000000005', tagName: '前端', sort: 5 },
  { id: '1900000000000000006', tagName: 'Docker', sort: 6 },
  { id: '1900000000000000007', tagName: '算法', sort: 7 },
  { id: '1900000000000000008', tagName: '踩坑记录', sort: 8 },
  { id: '1900000000000000009', tagName: 'Kafka', sort: 9 },
  { id: '1900000000000000010', tagName: 'Nginx', sort: 10 },
  { id: '1900000000000000011', tagName: 'Git', sort: 11 },
  { id: '1900000000000000012', tagName: 'Python', sort: 12 },
]
