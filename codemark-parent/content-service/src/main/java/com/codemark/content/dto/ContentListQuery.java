package com.codemark.content.dto;

/**
 * 列表筛选条件（契约 api.md 2.2）。
 *
 * <p>type/tagId 非数字一律<b>当未传</b> —— 与分页参数同一口径。
 * 注意 type=3 这种「数值合法但不存在」的值不做校验：匹配不到任何行、
 * 返回空列表就是最诚实的响应（筛选 ≠ 引用，见 Day13 决策 6）。</p>
 */
public record ContentListQuery(Integer type, Long tagId, ContentSort sort) {

    public static ContentListQuery of(String type, String tagId, String sort) {
        return new ContentListQuery(ParamParsers.intOrNull(type),
                ParamParsers.longOrNull(tagId), ContentSort.from(sort));
    }
}
