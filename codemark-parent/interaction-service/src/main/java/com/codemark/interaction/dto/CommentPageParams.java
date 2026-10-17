package com.codemark.interaction.dto;

/**
 * 评论列表的分页参数（契约 0.6 + 3.3）。与 content-service 的 {@code PageParams}
 * 同规则但**不复用那个类**：
 * interaction-service 依赖 content 的 DTO 会让两个服务的模型边界糊掉，规则重复三行比跨服务依赖便宜。
 */
public record CommentPageParams(long page, long size) {

    public static final long DEFAULT_PAGE = 1;
    public static final long DEFAULT_SIZE = 10;
    public static final long MAX_SIZE = 50;

    /**
     * 两条规则（与 Day13 决策 2 一致）：
     * <ul>
     * <li><b>非法值 = 当作未传</b>（非数字 / 空 / <1 → 默认 1/10），不 400。
     * 分页参数错不威胁数据完整性，为它抛 400 只会把错误日志填满垃圾。</li>
     * <li><b>size 上限 50</b> 是合法值的上限约定，与「非法当未传」是两回事。</li>
     * </ul>
     *
     * <p>
     * ⚠️ 归一化只影响取数，<b>不影响 total 的真实性</b> ——
     * total 是前端算总页数、判断"到底了"的唯一依据。
     * </p>
     */
    public static CommentPageParams of(Long page, Long size) {
        return new CommentPageParams(positiveOr(page, DEFAULT_PAGE),
                Math.min(positiveOr(size, DEFAULT_SIZE), MAX_SIZE));
    }

    /** 供 Mapper 用的 SQL offset。注意是 {@code (page-1)*size}，不是 {@code page*size}。 */
    public long offset() {
        return (page - 1) * size;
    }

    private static long positiveOr(Long value, long fallback) {
        return value == null || value < 1 ? fallback : value;
    }
}
