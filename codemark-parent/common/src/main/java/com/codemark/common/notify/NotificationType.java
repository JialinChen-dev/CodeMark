package com.codemark.common.notify;

import java.util.Set;

/**
 * 通知类型（契约 3.9）。
 *
 * <h3>为什么放 common 而不是各自的服务里</h3>
 * <p>它是<b>跨服务的契约</b>：content-service 写审核通知、interaction-service
 * 写点赞/评论通知、网关之外的任何地方都可能读它。两边各写一份的话，
 * 改了一边另一边<b>不会编译报错</b>，只会在运行时变成
 * 「作者收到一条挂着点赞标签的下架通知」。</p>
 *
 * <h3>🔴 4=审核 是 Review 抓出来的 P0</h3>
 * <p>审核通知原先复用 {@code 1/2}（点赞/评论），而那两个值已经有主人。
 * 后果不是「不好看」，而是<b>数据语义被污染</b>：</p>
 * <ul>
 *   <li>前端按 {@code type} 筛「点赞」会把下架通知筛出来；</li>
 *   <li>通知中心的类型标签显示「点赞」，作者点进去看到的是一条审核通知；</li>
 *   <li>去重键 {@code (receiver_id, type, related_id, actor_id)} 里 type 变成
 *       承载两种语义的槽位，「同一条内容被同一管理员审两次但结果不同」
 *       只能靠 related_id 侥幸区分。</li>
 * </ul>
 *
 * <p>还有一个更隐蔽的角度：<b>「通过」与「下架」也该是同一个 type</b> ——
 * 它们是同一件事的两个结果，靠 {@code content} 文案与内容的实际 status 区分。
 * 拆成 4/5 会让「审核类通知」的筛选条件要写 {@code type IN (4,5)}，
 * 而没人会记得这件事。</p>
 */
public final class NotificationType {

    private NotificationType() {
    }

    /** 有人赞了你的内容 */
    public static final int LIKE = 1;

    /** 有人评论了你的内容 */
    public static final int COMMENT = 2;

    /** 系统通知（{@code actor_id = 0}，无触发者） */
    public static final int SYSTEM = 3;

    /**
     * 内容审核结果通知。
     *
     * <p>通过与下架都是 4：区别在文案与内容当前 status，不在类型 ——
     * 把它们拆成两个值会让「筛审核类通知」变成 {@code IN (4,5)}，
     * 而调用点几乎不可能记得这件事。</p>
     */
    public static final int REVIEW = 4;

    /**
     * 全部合法类型。
     *
     * <h3>⚠️ 用 Set 而不是区间判断（review 抓出来的）</h3>
     * <p>{@code isKnown} 初版写的是 {@code type >= LIKE && type <= REVIEW} ——
     * 区间看起来等价于「1,2,3,4」，但它假设<b>类型值连续</b>。
     * 一旦有人把 {@code REVIEW} 改成 5 中间跳过某个值，
     * 或者将来插入 {@code type = 3.5} 这种想法，它就静默地放行了非法值。</p>
     *
     * <p>更现实的是反向的坑：这个区间表达式里出现两次数值<b>上下界</b>，
     * 新增一个类型时它一定是最��该改的地方，而「忘了改」的表现是
     * <b>通知静默丢弃</b>（{@code isKnown} 返回 false → 参数被当未传）——
     * 与 {@code NotificationController} 那个 switch 是<b>同一类 bug</b>，
     * 一周内犯了两次。</p>
     *
     * <p>集合写法让「合法类型有哪些」只有这一处声明，
     * 新增类型时编译器会提醒你（这个集合是 {@code isKnown} 唯一的真相）。</p>
     */
    private static final Set<Integer> KNOWN = Set.of(LIKE, COMMENT, SYSTEM, REVIEW);

    /** 全部合法类型的只读视图，供需要遍历的地方使用（如前端下拉选项同步）。 */
    public static Set<Integer> all() {
        return KNOWN;
    }

    /**
     * 是否是合法类型，供入参校验用。{@code null = 不筛}（契约 3.9 的查询参数语义）。
     *
     * <p>⚠️ 返回 false 时调用方一律<b>当未传</b>处理，不能报错 ——
     * 用户在筛选框里手输一个不存在的类型，看到「没有通知」比看到 400 更困惑。</p>
     */
    public static boolean isKnown(Integer type) {
        return type != null && KNOWN.contains(type);
    }
}
