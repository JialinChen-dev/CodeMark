package com.codemark.interaction.dto;

/**
 * 通知列表的分页参数（契约 0.6 + 3.9）。
 *
 * <p>与 {@link CommentPageParams} 同规则但<b>刻意不复用那个类</b> ——
 * 理由与它一样：两个 DTO 同在 interaction-service，共享一个类看着更 DRY，
 * 但通知的分页语义（未读数联动、按 type 筛选）将来会和评论分叉，
 * 到时候再拆比现在就分清楚更便宜。</p>
 *
 * <h3>⚠️ 这个类存在的原因：分页上限曾经是内联的裸字面量</h3>
 * <p>初版 {@code NotificationServiceImpl.list} 里写的是
 * {@code (size == null || size < 1) ? 10 : (int) Math.min(size, 50)}，
 * 而「上限 50」这个约定在本项目有 5 份定义（{@code PageParams}、
 * {@code AdminContentQuery}、{@code AdminUserPageParams}、
 * {@code CommentPageParams}、以及这一行）。</p>
 *
 * <p>漂移的代价是静默的：哪天有人把某处改成 100，
 * 「每页最多 50 条」这个契约约定就<b>只在那一个接口上失效</b>，
 * 而所有测试都还是绿的 —— 因为没有一处测试断言过这个数字。
 * 收进具名对象之后，至少它是一个可以被 import、可以被 grep 的东西。</p>
 *
 * <p>两条规则不变：<b>非法值 = 当作未传</b>（不 400），
 * <b>size 上限截断</b>是合法值的上限约定而非错误处理。
 * 归一化只影响取数，不影响 total 的真实性。</p>
 */
public record NotificationPageParams(long page, long size) {

    public static final long DEFAULT_PAGE = 1;
    public static final long DEFAULT_SIZE = 10;
    public static final long MAX_SIZE = 50;

    public static NotificationPageParams of(Long page, Long size) {
        return new NotificationPageParams(positiveOr(page, DEFAULT_PAGE),
                Math.min(positiveOr(size, DEFAULT_SIZE), MAX_SIZE));
    }

    /** 供 Mapper 用的 SQL offset。{@code (page-1)*size}，第 1 页是 0。 */
    public long offset() {
        return (page - 1) * size;
    }

    private static long positiveOr(Long value, long fallback) {
        return value == null || value < 1 ? fallback : value;
    }
}
