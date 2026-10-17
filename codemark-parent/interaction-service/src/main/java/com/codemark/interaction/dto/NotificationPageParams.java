package com.codemark.interaction.dto;

/**
 * 通知列表的分页参数（契约 0.6 + 3.9）。与 {@link CommentPageParams} 同规则但<b>刻意不复用那个类</b>：
 * 通知的分页语义将来会和评论分叉；「上限 50」曾以内联裸字面量散落 5 份定义（{@code PageParams}、
 * {@code AdminContentQuery}、{@code AdminUserPageParams}、{@code CommentPageParams}
 * 与本类），漂移时只有那一个接口静默失效且测试仍绿。
 */
public record NotificationPageParams(long page, long size) {

    public static final long DEFAULT_PAGE = 1;
    public static final long DEFAULT_SIZE = 10;
    public static final long MAX_SIZE = 50;

    /**
     * 两条规则不变：<b>非法值 = 当作未传</b>（不 400），
     * <b>size 上限截断</b>是合法值的上限约定而非错误处理。
     * 归一化只影响取数，不影响 total 的真实性。
     */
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
