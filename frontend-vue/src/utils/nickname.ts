/**
 * 用户昵称的取值与展示（Day26）。
 * ------------------------------------------------------------
 * 为什么需要它：库里真的有 nickname 为 NULL 的行 ——
 * 早期注册的 test / test2 / day10chk90177 / test4 这几个账号没填昵称。
 * 契约（api.md 2.1 的 AuthorBrief）把 nickname 定义成 `string`（非空），
 * 后端已改成兜底，但前端仍必须自己守，原因有三：
 *
 *   ① 降级路径会自己造对象 —— user-service 挂掉时
 *      CommentAssembler.byIds 用占位 UserBriefVO，此时字段形状不受契约约束；
 *   ② 「非空」不等于「非空白」，而 isBlank 的数据照样能让 `[0]` 取到无意义的空格；
 *   ③ 前后端分批部署 —— 前端先上线时仍会吃到旧后端的 null。
 *
 * ⚠️ **这不是过度设计，是一次真实事故的复盘**：
 *   nickname.slice() 抛错 → 整棵评论树渲染中断 → 页面爆红，
 *   且此后返回首页、点发送、点展开**全部失效** ——
 *   症状与「渲染这一处出错」完全不成比例，导致第一反应会去查路由和接口。
 *
 * ⚠️ 通用招：**一个字段有多处消费时就只在一处兜底**。
 *   散着写 `?? ''` 有 5 个调用点，漏一处就又崩一次，而且崩点还各不相同。
 */

/** 昵称完全缺失时的兜底。带 id 是为了区分「多个无名账号」——写死文案会让它们重名 */
export const UNKNOWN_NAME = '未命名用户'

/**
 * 取昵称，永远返回非空的字符串。
 *
 * @param user 可能为 null 的用户对象（降级路径会给占位对象，也可能给 null）
 * @param fallback 该用户完全没有对象时用谁的标识（一般是这条内容的作者 id）
 */
export function nicknameOf(
  user: { nickname?: string | null } | null | undefined,
  fallback?: string | number | null,
): string {
  const nick = user?.nickname
  if (typeof nick === 'string' && nick.trim() !== '') {
    return nick
  }
  return fallback !== undefined && fallback !== null && String(fallback) !== ''
    ? `用户${fallback}`
    : UNKNOWN_NAME
}

/**
 * 昵称首字，用作无头像时的字母头像。
 *
 * <p>只对拉丁字母取首字母：中文用单字做「字母头像」视觉重量很奇怪
 * （一个方块里孤零零一个字，还会和紧跟其后的昵称首字重复），
 * 英文用户名取首字母才符合这个模式的原始意图。</p>
 */
export function nicknameInitial(nickname: string | null | undefined): string {
  return /^[A-Za-z]/.test(nickname ?? '') ? (nickname as string).slice(0, 1).toUpperCase() : '·'
}