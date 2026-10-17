package com.codemark.content.dto;

/**
 * 分页参数（契约 api.md 0.6 + Day13 决策 2）。
 */
public record PageParams(long page, long size) {

    public static final long DEFAULT_PAGE = 1;
    public static final long DEFAULT_SIZE = 10;
    public static final long MAX_SIZE = 50;

    /**
     * 归一化入口。两条刻意的规则，都是反直觉的：
     * <ul>
     * <li><b>非法值 = 当作未传</b>（小于 1 / 非数字 / 空 → 回退默认 1/10），不是 400，
     * 也不是 clamp。错误处理的力度要和错误的代价匹配：分页参数错（爬虫、手滑、
     * 前端 bug）不威胁数据完整性，为它抛 400 只会让错误日志被垃圾填满。</li>
     * <li><b>size 上限 50 截断</b>是合法值的上限约定，与「非法当未传」是两回事。</li>
     * </ul>
     *
     * <p>
     * 参数归一化只改取数参数（page/size），<b>永远不影响 total 的真实性</b> ——
     * total 是前端算总页数、判断「到底了」的唯一依据。
     * </p>
     */
    public static PageParams of(String page, String size) {
        return new PageParams(positiveOr(ParamParsers.longOrNull(page), DEFAULT_PAGE),
                Math.min(positiveOr(ParamParsers.longOrNull(size), DEFAULT_SIZE), MAX_SIZE));
    }

    private static long positiveOr(Long value, long fallback) {
        return value == null || value < 1 ? fallback : value;
    }
}
