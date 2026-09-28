package com.codemark.content.dto;

/**
 * 列表排序口径（契约 api.md 2.2 + Day13 决策 3）。
 *
 * <p>用枚举字符串而非 orderBy+direction 两个参数：不暴露数据库字段名
 * （少一个 SQL 注入面），二期加 recommend 只改枚举、契约不动。
 * 非法值回退 LATEST —— 与分页参数同一口径：筛选类参数宽容回退。</p>
 */
public enum ContentSort {

    /** 最新：ORDER BY id DESC —— 雪花 ID 时间有序，走主键索引，免 filesort */
    LATEST,

    /** 最热：like*3 + view 加权，系数是可调的产品值 */
    HOT;

    public static ContentSort from(String raw) {
        if (raw == null || raw.isBlank()) {
            return LATEST;
        }
        try {
            return valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return LATEST;
        }
    }
}
